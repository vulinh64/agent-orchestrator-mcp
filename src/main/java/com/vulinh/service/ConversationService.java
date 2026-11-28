package com.vulinh.service;

import static com.vulinh.service.CoordinationValidation.checkCapacity;
import static com.vulinh.service.CoordinationValidation.requireUuid;
import static com.vulinh.service.CoordinationValidation.validate;

import module java.base;

import com.vulinh.config.McpEvictionProperties;
import com.vulinh.data.Agent;
import com.vulinh.data.Answer;
import com.vulinh.data.PendingQuestion;
import com.vulinh.data.Question;
import lombok.Builder;
import lombok.Locked;
import lombok.RequiredArgsConstructor;
import lombok.With;
import org.springframework.stereotype.Service;

/** Owns conversations; nested locking is always conversation lock then agent registry lock. */
@Service
@RequiredArgsConstructor
public class ConversationService {

  public static final int MAX_ENTRIES = 8912;
  public static final int MAX_QUESTIONS_PER_SENDER = 1024;
  public static final int MAX_TEXT_LENGTH = 32768;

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

  @Locked.Write("conversationsLock")
  public Question askQuestion(UUID token, UUID to, UUID requestId, String text) {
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

      return existing;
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

    return question;
  }

  @Locked.Write("conversationsLock")
  public Answer answerQuestion(UUID token, UUID questionId, String text) {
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

      return existing;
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

    return answer;
  }

  @Locked.Read("conversationsLock")
  public List<PendingQuestion> pollQuestion(UUID token) {
    var agentId = agentRegistry.authenticate(token).id();
    var now = clock.instant();

    return questions.values().stream()
        .filter(
            question ->
                question.to().equals(agentId)
                    && !answers.containsKey(question.id())
                    && !isExpired(question, now))
        .map(this::toPendingQuestion)
        .toList();
  }

  @Locked.Read("conversationsLock")
  public List<Answer> pollAnswer(UUID token, UUID questionId) {
    var agentId = agentRegistry.authenticate(token).id();

    var question = requireQuestion(questionId);

    if (!question.from().equals(agentId)) {
      throw new IllegalArgumentException("Only the question sender may poll its answer");
    }

    var answer = answers.get(questionId);

    return answer == null ? List.of() : List.of(answer);
  }

  @Locked.Write("conversationsLock")
  public Question cancelQuestion(UUID token, UUID questionId) {
    var agentId = agentRegistry.authenticate(token).id();

    var question = requireQuestion(questionId);

    if (!question.from().equals(agentId)) {
      throw new IllegalArgumentException("Only the question sender may cancel it");
    }

    removeQuestion(question);

    return question;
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
    questionRequests.remove(requestKey(question.from(), question.requestId()));
    questionsPerSender.computeIfPresent(
        question.from(), (_, count) -> count > 1 ? count - 1 : null);
  }

  private static RequestKey requestKey(UUID from, UUID requestId) {
    return RequestKey.builder().from(from).requestId(requestId).build();
  }

  @Builder
  @With
  private record RequestKey(UUID from, UUID requestId) {}
}
