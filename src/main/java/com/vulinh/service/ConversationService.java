package com.vulinh.service;

import static com.vulinh.service.CoordinationValidation.checkCapacity;
import static com.vulinh.service.CoordinationValidation.requireUuid;
import static com.vulinh.service.CoordinationValidation.validate;

import module java.base;

import com.vulinh.config.McpEvictionProperties;
import com.vulinh.data.Agent;
import com.vulinh.data.Answer;
import com.vulinh.data.AnswerHeader;
import com.vulinh.data.ConversationSnapshot;
import com.vulinh.data.PendingQuestion;
import com.vulinh.data.Question;
import com.vulinh.data.QuestionHeader;
import com.vulinh.data.SentAnswer;
import com.vulinh.data.SentQuestion;
import com.vulinh.utils.TextUtils;
import lombok.Builder;
import lombok.Locked;
import lombok.With;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Owns conversations; nested locking is always conversation lock then agent registry lock. */
@Service
public class ConversationService {

  public static final int MAX_ENTRIES = 8912;
  public static final int MAX_QUESTIONS_PER_SENDER = 1024;
  public static final int MAX_TEXT_LENGTH = 32768;
  public static final int EXCERPT_LENGTH = 512;
  // Run IDs occupy bits 32-51 and the per-run counter bits 0-31, so sequences stay below 2^53 and
  // remain exact in JSON/JavaScript clients.
  public static final long MAX_RUN_ID = 1L << 20;

  private final McpEvictionProperties evictionProperties;
  private final AgentRegistry agentRegistry;
  private final Clock clock;

  @SuppressWarnings("unused")
  private final ReadWriteLock conversationsLock = new ReentrantReadWriteLock();

  // Guarded together so pending questions, answers and indexes form a consistent view.
  private final Map<UUID, Question> questions = new LinkedHashMap<>();
  private final Map<UUID, Answer> answers = new HashMap<>();
  private final Map<RequestKey, UUID> questionRequests = new HashMap<>();
  private final Map<UUID, Integer> questionsPerSender = new HashMap<>();
  // Change numbers assigned when a question or answer is created; drive poll_updates cursors.
  private final Map<UUID, Long> questionSequences = new HashMap<>();
  private final Map<UUID, Long> answerSequences = new HashMap<>();
  // Each server run picks a random run ID and numbers its changes from runId * 2^32, so a cursor
  // from another run falls outside this run's range and is rejected instead of silently hiding new
  // entries. Unlike a wall-clock origin, this is immune to the host clock stepping backwards.
  private final long sequenceOrigin;
  private long sequence;

  @Autowired
  public ConversationService(
      McpEvictionProperties evictionProperties, AgentRegistry agentRegistry, Clock clock) {
    this(evictionProperties, agentRegistry, clock, new SecureRandom().nextLong(1, MAX_RUN_ID));
  }

  /** Creates the service with a fixed run ID in {@code [1, MAX_RUN_ID)}; used by tests. */
  public ConversationService(
      McpEvictionProperties evictionProperties,
      AgentRegistry agentRegistry,
      Clock clock,
      long runId) {
    if (runId < 1 || runId >= MAX_RUN_ID) {
      throw new IllegalArgumentException("runId must be in [1, %d)".formatted(MAX_RUN_ID));
    }

    this.evictionProperties = evictionProperties;
    this.agentRegistry = agentRegistry;
    this.clock = clock;
    this.sequenceOrigin = runId << 32;
    this.sequence = sequenceOrigin;
  }

  @Locked.Write("conversationsLock")
  public SentQuestion askQuestion(UUID token, UUID to, UUID requestId, String text) {
    var from = agentRegistry.authenticate(token).id();

    agentRegistry.requireAgent(to);
    requireUuid(requestId, "requestId");
    validate(text, "text", MAX_TEXT_LENGTH);

    var existingId = questionRequests.get(requestKey(from, requestId));

    if (existingId != null) {
      var existing = requireQuestion(existingId);

      if (!existing.to().equals(to) || !existing.text().equals(text)) {
        throw new IllegalArgumentException("requestId already used with different question data");
      }

      return toSentQuestion(existing);
    }

    checkCapacity(questions.size(), MAX_ENTRIES, "Question");

    checkCapacity(
        questionsPerSender.getOrDefault(from, 0), MAX_QUESTIONS_PER_SENDER, "Per-agent question");

    var now = clock.instant();

    var question =
        Question.builder()
            .id(UUID.randomUUID())
            .requestId(requestId)
            .from(from)
            .to(to)
            .text(text)
            .createdAt(now)
            .expiresAt(now.plus(evictionProperties.questionTimeout()))
            .build();

    questions.put(question.id(), question);
    questionRequests.put(requestKey(from, requestId), question.id());
    questionsPerSender.merge(from, 1, Integer::sum);
    questionSequences.put(question.id(), ++sequence);

    return toSentQuestion(question);
  }

  @Locked.Write("conversationsLock")
  public SentAnswer answerQuestion(UUID token, UUID questionId, String text) {
    var agentId = agentRegistry.authenticate(token).id();

    var question = requireQuestion(questionId);

    if (!question.to().equals(agentId)) {
      throw new IllegalArgumentException("Only the question recipient may answer");
    }

    validate(text, "text", MAX_TEXT_LENGTH);

    var existing = answers.get(questionId);

    if (existing != null) {
      if (!existing.text().equals(text)) {
        throw new IllegalArgumentException("Question already has a different answer");
      }

      return toSentAnswer(question, existing);
    }

    checkCapacity(answers.size(), MAX_ENTRIES, "Answer");

    var now = clock.instant();

    var answer =
        Answer.builder()
            .questionId(questionId)
            .from(agentId)
            .text(text)
            .createdAt(now)
            .retainedUntil(now.plus(evictionProperties.answerRetention()))
            .build();

    answers.put(questionId, answer);
    answerSequences.put(questionId, ++sequence);

    return toSentAnswer(question, answer);
  }

  /**
   * Returns excerpt-only headers of unanswered questions to the caller and of answers to the
   * caller's questions, limited to entries created after {@code afterSequence} when it is given.
   * Cursors outside this server run's range are rejected.
   */
  @Locked.Read("conversationsLock")
  public ConversationSnapshot pollUpdates(UUID token, Long afterSequence) {
    var agentId = agentRegistry.authenticate(token).id();

    // A cursor outside this run's range is stale (e.g. from before a restart) or invented and
    // would silently hide new entries.
    if (afterSequence != null && (afterSequence < sequenceOrigin || afterSequence > sequence)) {
      throw new IllegalArgumentException(
          "afterSequence %d is not a sequence from this server run; poll without afterSequence to resync"
              .formatted(afterSequence));
    }

    var after = afterSequence == null ? sequenceOrigin : afterSequence;
    var now = clock.instant();

    var incoming =
        questions.values().stream()
            .filter(
                question ->
                    question.to().equals(agentId)
                        && !answers.containsKey(question.id())
                        && !isExpired(question, now)
                        && questionSequences.get(question.id()) > after)
            .map(this::toQuestionHeader)
            .toList();

    var answered =
        questions.values().stream()
            .filter(
                question ->
                    question.from().equals(agentId)
                        && answers.containsKey(question.id())
                        && !isExpired(question, now)
                        && answerSequences.get(question.id()) > after)
            .map(question -> toAnswerHeader(answers.get(question.id())))
            .toList();

    return ConversationSnapshot.builder()
        .sequence(sequence)
        .incoming(incoming)
        .answered(answered)
        .build();
  }

  @Locked.Read("conversationsLock")
  public PendingQuestion getQuestion(UUID token, UUID questionId) {
    var agentId = agentRegistry.authenticate(token).id();

    var question = requireQuestion(questionId);

    if (!question.to().equals(agentId)) {
      throw new IllegalArgumentException("Only the question recipient may read it");
    }

    if (answers.containsKey(questionId)) {
      throw new IllegalArgumentException("Question already answered: %s".formatted(questionId));
    }

    return toPendingQuestion(question);
  }

  @Locked.Read("conversationsLock")
  public List<Answer> getAnswer(UUID token, UUID questionId) {
    var agentId = agentRegistry.authenticate(token).id();

    var question = requireQuestion(questionId);

    if (!question.from().equals(agentId)) {
      throw new IllegalArgumentException("Only the question sender may read its answer");
    }

    var answer = answers.get(questionId);

    return answer == null ? List.of() : List.of(answer);
  }

  @Locked.Write("conversationsLock")
  public SentQuestion cancelQuestion(UUID token, UUID questionId) {
    var agentId = agentRegistry.authenticate(token).id();

    var question = requireQuestion(questionId);

    if (!question.from().equals(agentId)) {
      throw new IllegalArgumentException("Only the question sender may cancel it");
    }

    removeQuestion(question);

    return toSentQuestion(question);
  }

  @Locked.Write("conversationsLock")
  public Agent unregister(UUID token) {
    var agent = agentRegistry.unregister(token);

    removeQuestionsOf(Set.of(agent.id()));

    return agent;
  }

  @Locked.Write("conversationsLock")
  public void evictExpiredEntries() {
    removeExpiredQuestions();
    evictIdleAgents();
  }

  /** Removes unanswered questions past their deadline and answered ones past retention. */
  @Locked.Write("conversationsLock")
  public void removeExpiredQuestions() {
    var now = clock.instant();

    removeQuestionsIf(question -> isExpired(question, now));
  }

  @Locked.Write("conversationsLock")
  public void evictIdleAgents() {
    removeQuestionsOf(agentRegistry.evictIdleAgents());
  }

  // Caller holds conversationsLock.
  private Question requireQuestion(UUID id) {
    var question = id == null ? null : questions.get(id);

    if (question == null || isExpired(question, clock.instant())) {
      throw new IllegalArgumentException("Unknown question: %s".formatted(id));
    }

    return question;
  }

  // Caller holds conversationsLock.
  private boolean isExpired(Question question, Instant now) {
    var answer = answers.get(question.id());

    var deadline = answer == null ? question.expiresAt() : answer.retainedUntil();

    return !deadline.isAfter(now);
  }

  // Caller holds conversationsLock; the sender exists because removing an agent removes its
  // questions under the conversation write lock.
  private PendingQuestion toPendingQuestion(Question question) {
    var sender = agentRegistry.requireAgent(question.from());

    return PendingQuestion.builder()
        .id(question.id())
        .from(question.from())
        .fromName(sender.name())
        .fromRole(sender.role())
        .text(question.text())
        .expiresAt(question.expiresAt())
        .build();
  }

  // Caller holds conversationsLock; see toPendingQuestion for why the sender exists.
  private QuestionHeader toQuestionHeader(Question question) {
    var sender = agentRegistry.requireAgent(question.from());
    var excerpt = TextUtils.excerpt(question.text(), EXCERPT_LENGTH);

    return QuestionHeader.builder()
        .id(question.id())
        .from(question.from())
        .fromName(sender.name())
        .fromRole(sender.role())
        .textLength(question.text().length())
        .excerpt(excerpt)
        .truncated(excerpt.length() < question.text().length())
        .createdAt(question.createdAt())
        .expiresAt(question.expiresAt())
        .build();
  }

  // Caller holds conversationsLock for writing.
  private void removeQuestionsOf(Set<UUID> agentIds) {
    if (!agentIds.isEmpty()) {
      removeQuestionsIf(
          question -> agentIds.contains(question.from()) || agentIds.contains(question.to()));
    }
  }

  // Caller holds conversationsLock for writing.
  private void removeQuestionsIf(Predicate<Question> predicate) {
    questions.values().stream().filter(predicate).toList().forEach(this::removeQuestion);
  }

  // Caller holds conversationsLock for writing.
  private void removeQuestion(Question question) {
    questions.remove(question.id());
    answers.remove(question.id());
    questionSequences.remove(question.id());
    answerSequences.remove(question.id());
    questionRequests.remove(requestKey(question.from(), question.requestId()));
    questionsPerSender.computeIfPresent(
        question.from(), (_, count) -> count > 1 ? count - 1 : null);
  }

  private static RequestKey requestKey(UUID from, UUID requestId) {
    return RequestKey.builder().from(from).requestId(requestId).build();
  }

  private static SentQuestion toSentQuestion(Question question) {
    return SentQuestion.builder()
        .id(question.id())
        .requestId(question.requestId())
        .to(question.to())
        .textLength(question.text().length())
        .createdAt(question.createdAt())
        .expiresAt(question.expiresAt())
        .build();
  }

  private static AnswerHeader toAnswerHeader(Answer answer) {
    var excerpt = TextUtils.excerpt(answer.text(), EXCERPT_LENGTH);

    return AnswerHeader.builder()
        .questionId(answer.questionId())
        .from(answer.from())
        .textLength(answer.text().length())
        .excerpt(excerpt)
        .truncated(excerpt.length() < answer.text().length())
        .createdAt(answer.createdAt())
        .retainedUntil(answer.retainedUntil())
        .build();
  }

  private static SentAnswer toSentAnswer(Question question, Answer answer) {
    return SentAnswer.builder()
        .questionId(answer.questionId())
        .to(question.from())
        .textLength(answer.text().length())
        .createdAt(answer.createdAt())
        .retainedUntil(answer.retainedUntil())
        .build();
  }

  @Builder
  @With
  private record RequestKey(UUID from, UUID requestId) {}
}
