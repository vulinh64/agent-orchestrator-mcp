package com.vulinh.service;

import static com.vulinh.service.CoordinationValidation.checkCapacity;
import static com.vulinh.service.CoordinationValidation.requireUuid;
import static com.vulinh.service.CoordinationValidation.validate;

import module java.base;

import com.vulinh.config.McpProperties;
import com.vulinh.config.McpProperties.Eviction;
import com.vulinh.data.Agent;
import com.vulinh.data.Answer;
import com.vulinh.data.AnswerHeader;
import com.vulinh.data.ConversationSnapshot;
import com.vulinh.data.PendingQuestion;
import com.vulinh.data.Question;
import com.vulinh.data.QuestionHeader;
import com.vulinh.data.SentAnswer;
import com.vulinh.data.SentQuestion;
import com.vulinh.data.admin.AdminAnswerDetail;
import com.vulinh.data.admin.AdminAnswerSummary;
import com.vulinh.data.admin.AdminEvent;
import com.vulinh.data.admin.AdminQuestionDetail;
import com.vulinh.data.admin.AdminQuestionSummary;
import com.vulinh.data.admin.ConversationCounts;
import com.vulinh.data.admin.PendingCounts;
import com.vulinh.data.admin.QuestionStatus;
import com.vulinh.utils.SecureRandomUtils;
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

  private final Eviction eviction;
  private final AgentRegistry agentRegistry;
  private final Clock clock;
  private final AdminEventSink events;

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
      McpProperties properties, AgentRegistry agentRegistry, Clock clock, AdminEventSink events) {
    this(properties, agentRegistry, clock, SecureRandomUtils.nextLong(1, MAX_RUN_ID), events);
  }

  /** Creates the service without an admin event stream; used by tests. */
  public ConversationService(McpProperties properties, AgentRegistry agentRegistry, Clock clock) {
    this(properties, agentRegistry, clock, AdminEventSink.NONE);
  }

  /** Creates the service with a fixed run ID in {@code [1, MAX_RUN_ID)}; used by tests. */
  public ConversationService(
      McpProperties properties, AgentRegistry agentRegistry, Clock clock, long runId) {
    this(properties, agentRegistry, clock, runId, AdminEventSink.NONE);
  }

  /** Creates the service with a fixed run ID and an admin event sink; used by tests. */
  public ConversationService(
      McpProperties properties,
      AgentRegistry agentRegistry,
      Clock clock,
      long runId,
      AdminEventSink events) {
    if (runId < 1 || runId >= MAX_RUN_ID) {
      throw new IllegalArgumentException("runId must be in [1, %d)".formatted(MAX_RUN_ID));
    }

    this.eviction = properties.eviction();
    this.agentRegistry = agentRegistry;
    this.clock = clock;
    this.events = events;
    this.sequenceOrigin = runId << 32;
    this.sequence = sequenceOrigin;
  }

  @Locked.Write("conversationsLock")
  public SentQuestion askQuestion(UUID token, UUID to, UUID requestId, String text) {
    var sender = agentRegistry.authenticate(token);
    var from = sender.id();

    var recipient = agentRegistry.requireAgent(to);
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
            .id(SecureRandomUtils.randomUuid())
            .requestId(requestId)
            .from(from)
            .to(to)
            .text(text)
            .createdAt(now)
            .expiresAt(now.plus(eviction.questionTimeout()))
            .build();

    questions.put(question.id(), question);
    questionRequests.put(requestKey(from, requestId), question.id());
    questionsPerSender.merge(from, 1, Integer::sum);
    questionSequences.put(question.id(), ++sequence);

    var excerpt = TextUtils.excerpt(text, EXCERPT_LENGTH);

    events.publish(
        AdminEvent.builder()
            .type(AdminEvent.Type.QUESTION_ASKED)
            .timestamp(now)
            .questionId(question.id())
            .from(AgentRegistry.toRef(sender))
            .to(AgentRegistry.toRef(recipient))
            .textLength(text.length())
            .excerpt(excerpt)
            .truncated(excerpt.length() < text.length())
            .expiresAt(question.expiresAt())
            .build());

    return toSentQuestion(question);
  }

  @Locked.Write("conversationsLock")
  public SentAnswer answerQuestion(UUID token, UUID questionId, String text) {
    var answerer = agentRegistry.authenticate(token);
    var agentId = answerer.id();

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
            .retainedUntil(now.plus(eviction.answerRetention()))
            .build();

    answers.put(questionId, answer);
    answerSequences.put(questionId, ++sequence);

    var excerpt = TextUtils.excerpt(text, EXCERPT_LENGTH);

    events.publish(
        AdminEvent.builder()
            .type(AdminEvent.Type.QUESTION_ANSWERED)
            .timestamp(now)
            .questionId(questionId)
            .from(AgentRegistry.toRef(agentRegistry.requireAgent(question.from())))
            .to(AgentRegistry.toRef(answerer))
            .textLength(text.length())
            .excerpt(excerpt)
            .truncated(excerpt.length() < text.length())
            .retainedUntil(answer.retainedUntil())
            .build());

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
    var sender = agentRegistry.authenticate(token);
    var agentId = sender.id();

    var question = requireQuestion(questionId);

    if (!question.from().equals(agentId)) {
      throw new IllegalArgumentException("Only the question sender may cancel it");
    }

    removeQuestion(question);

    events.publish(
        AdminEvent.builder()
            .type(AdminEvent.Type.QUESTION_CANCELLED)
            .timestamp(clock.instant())
            .questionId(questionId)
            .from(AgentRegistry.toRef(sender))
            .to(AgentRegistry.toRef(agentRegistry.requireAgent(question.to())))
            .build());

    return toSentQuestion(question);
  }

  @Locked.Write("conversationsLock")
  public Agent unregister(UUID token) {
    var agent = agentRegistry.unregister(token);

    publishAgentRemoved(
        AdminEvent.Type.AGENT_UNREGISTERED,
        agent,
        removeQuestionsOf(List.of(agent)).get(agent.id()),
        null);

    return agent;
  }

  /**
   * Removes an agent and its conversations on behalf of an administrator, as if it had
   * unregistered. Returns false when no such agent exists.
   */
  @Locked.Write("conversationsLock")
  public boolean removeAgentForAdmin(UUID id) {
    var removed = agentRegistry.removeById(id);

    removed.ifPresent(
        agent ->
            publishAgentRemoved(
                AdminEvent.Type.AGENT_UNREGISTERED,
                agent,
                removeQuestionsOf(List.of(agent)).get(agent.id()),
                AdminEvent.BY_ADMIN));

    return removed.isPresent();
  }

  /**
   * Removes an unexpired question and any answer on behalf of an administrator, as if its sender
   * had cancelled it. Returns false when the question is unknown or expired.
   */
  @Locked.Write("conversationsLock")
  public boolean removeQuestionForAdmin(UUID id) {
    var question = id == null ? null : questions.get(id);

    if (question == null || isExpired(question, clock.instant())) {
      return false;
    }

    removeQuestion(question);

    events.publish(
        AdminEvent.builder()
            .type(AdminEvent.Type.QUESTION_CANCELLED)
            .timestamp(clock.instant())
            .questionId(question.id())
            .from(AgentRegistry.toRef(agentRegistry.requireAgent(question.from())))
            .to(AgentRegistry.toRef(agentRegistry.requireAgent(question.to())))
            .by(AdminEvent.BY_ADMIN)
            .build());

    return true;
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

    for (var question : questions.values().stream().filter(q -> isExpired(q, now)).toList()) {
      var status = statusOf(question);

      removeQuestion(question);

      // Both participants still exist: removing an agent removes its questions first.
      events.publish(
          AdminEvent.builder()
              .type(AdminEvent.Type.QUESTION_EXPIRED)
              .timestamp(now)
              .questionId(question.id())
              .from(AgentRegistry.toRef(agentRegistry.requireAgent(question.from())))
              .to(AgentRegistry.toRef(agentRegistry.requireAgent(question.to())))
              .status(status)
              .build());
    }
  }

  @Locked.Write("conversationsLock")
  public void evictIdleAgents() {
    var evicted = agentRegistry.evictIdleAgents();
    var removed = removeQuestionsOf(evicted);

    evicted.forEach(
        agent ->
            publishAgentRemoved(
                AdminEvent.Type.AGENT_EVICTED, agent, removed.get(agent.id()), null));
  }

  /**
   * Runs {@code reader} under the conversation and agent read locks, so it observes no concurrent
   * change and no admin event is published meanwhile. Admin snapshots use this to report an exact
   * event sequence.
   */
  @Locked.Read("conversationsLock")
  public <T> T readConsistently(Supplier<T> reader) {
    return agentRegistry.readLocked(reader);
  }

  /**
   * Lists unexpired questions for the admin API, newest first. Null filters match everything.
   * Exposes neither request IDs nor tokens.
   */
  @Locked.Read("conversationsLock")
  public List<AdminQuestionSummary> listQuestionsForAdmin(
      UUID from, UUID to, QuestionStatus status) {
    var now = clock.instant();

    return questions.values().stream()
        .filter(
            question ->
                !isExpired(question, now)
                    && (from == null || question.from().equals(from))
                    && (to == null || question.to().equals(to))
                    && (status == null || statusOf(question) == status))
        .map(this::toAdminSummary)
        .toList()
        .reversed();
  }

  /** Returns an unexpired question with full texts, or empty when unknown or expired. */
  @Locked.Read("conversationsLock")
  public Optional<AdminQuestionDetail> findQuestionForAdmin(UUID id) {
    var question = id == null ? null : questions.get(id);

    if (question == null || isExpired(question, clock.instant())) {
      return Optional.empty();
    }

    var answer = answers.get(id);

    return Optional.of(
        AdminQuestionDetail.builder()
            .id(question.id())
            .status(statusOf(question))
            .from(AgentRegistry.toRefWithRole(agentRegistry.requireAgent(question.from())))
            .to(AgentRegistry.toRefWithRole(agentRegistry.requireAgent(question.to())))
            .createdAt(question.createdAt())
            .expiresAt(question.expiresAt())
            .textLength(question.text().length())
            .text(question.text())
            .answer(
                answer == null
                    ? null
                    : AdminAnswerDetail.builder()
                        .createdAt(answer.createdAt())
                        .retainedUntil(answer.retainedUntil())
                        .textLength(answer.text().length())
                        .text(answer.text())
                        .build())
            .build());
  }

  /** Counts retained entries, including expired ones awaiting cleanup, as the limits do. */
  @Locked.Read("conversationsLock")
  public ConversationCounts countsForAdmin() {
    return ConversationCounts.builder()
        .questions(questions.size())
        .pending(questions.size() - answers.size())
        .answered(answers.size())
        .answers(answers.size())
        .highestPerSender(
            questionsPerSender.values().stream().mapToInt(Integer::intValue).max().orElse(0))
        .build();
  }

  /**
   * Counts unexpired, unanswered questions per recipient and per sender for the admin agent list,
   * without building summaries, so the read lock is held only briefly.
   */
  @Locked.Read("conversationsLock")
  public PendingCounts pendingCountsForAdmin() {
    var now = clock.instant();
    var incoming = new HashMap<UUID, Integer>();
    var outgoing = new HashMap<UUID, Integer>();

    for (var question : questions.values()) {
      if (!answers.containsKey(question.id()) && !isExpired(question, now)) {
        incoming.merge(question.to(), 1, Integer::sum);
        outgoing.merge(question.from(), 1, Integer::sum);
      }
    }

    return PendingCounts.builder().incoming(incoming).outgoing(outgoing).build();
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

  // Caller holds conversationsLock.
  private QuestionStatus statusOf(Question question) {
    return answers.containsKey(question.id()) ? QuestionStatus.ANSWERED : QuestionStatus.PENDING;
  }

  // Caller holds conversationsLock; both participants exist while the question does.
  private AdminQuestionSummary toAdminSummary(Question question) {
    var excerpt = TextUtils.excerpt(question.text(), EXCERPT_LENGTH);
    var answer = answers.get(question.id());

    return AdminQuestionSummary.builder()
        .id(question.id())
        .status(statusOf(question))
        .from(AgentRegistry.toRef(agentRegistry.requireAgent(question.from())))
        .to(AgentRegistry.toRef(agentRegistry.requireAgent(question.to())))
        .createdAt(question.createdAt())
        .expiresAt(question.expiresAt())
        .textLength(question.text().length())
        .excerpt(excerpt)
        .truncated(excerpt.length() < question.text().length())
        .answer(answer == null ? null : toAdminAnswerSummary(answer))
        .build();
  }

  // Caller holds conversationsLock for writing.
  private void publishAgentRemoved(
      AdminEvent.Type type, Agent agent, int removedQuestions, String by) {
    events.publish(
        AdminEvent.builder()
            .type(type)
            .timestamp(clock.instant())
            .agent(AgentRegistry.toRefWithRole(agent))
            .removedQuestions(removedQuestions)
            .by(by)
            .build());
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

  // Caller holds conversationsLock for writing. Returns, per agent, how many of the removed
  // questions it sent or received; a question between two removed agents counts for both.
  private Map<UUID, Integer> removeQuestionsOf(List<Agent> removedAgents) {
    var ids = removedAgents.stream().map(Agent::id).collect(Collectors.toUnmodifiableSet());
    var counts = new HashMap<UUID, Integer>();

    ids.forEach(id -> counts.put(id, 0));

    if (ids.isEmpty()) {
      return counts;
    }

    for (var question : questions.values().stream().toList()) {
      var fromRemoved = ids.contains(question.from());
      var toRemoved = ids.contains(question.to());

      if (fromRemoved || toRemoved) {
        if (fromRemoved) {
          counts.merge(question.from(), 1, Integer::sum);
        }

        if (toRemoved && !question.to().equals(question.from())) {
          counts.merge(question.to(), 1, Integer::sum);
        }

        removeQuestion(question);
      }
    }

    return counts;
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

  private static AdminAnswerSummary toAdminAnswerSummary(Answer answer) {
    var excerpt = TextUtils.excerpt(answer.text(), EXCERPT_LENGTH);

    return AdminAnswerSummary.builder()
        .createdAt(answer.createdAt())
        .retainedUntil(answer.retainedUntil())
        .textLength(answer.text().length())
        .excerpt(excerpt)
        .truncated(excerpt.length() < answer.text().length())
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
