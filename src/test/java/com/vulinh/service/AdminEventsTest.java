package com.vulinh.service;

import static org.junit.jupiter.api.Assertions.*;

import module java.base;

import com.vulinh.MutableClock;
import com.vulinh.config.McpProperties;
import com.vulinh.data.Registration;
import com.vulinh.data.admin.AdminEvent;
import com.vulinh.data.admin.AdminEvent.Type;
import com.vulinh.data.admin.AdminQuestionSummary;
import com.vulinh.data.admin.QuestionStatus;
import org.junit.jupiter.api.Test;

class AdminEventsTest {

  private final MutableClock clock = MutableClock.startingAt("2026-01-01T00:00:00Z");
  private final McpProperties properties = McpProperties.builder().build();
  private final McpProperties.Eviction eviction = properties.eviction();
  private final List<AdminEvent> events = new CopyOnWriteArrayList<>();
  private final AgentRegistry registry = new AgentRegistry(properties, clock, events::add);
  private final ConversationService conversations =
      new ConversationService(properties, registry, clock, 3, events::add);

  @Test
  void publishesRegistrationOnlyForNewAgents() {
    var requestId = UUID.randomUUID();

    var agent = registry.register(requestId, "Alpha", "Builder");
    registry.register(requestId, "Alpha", "Builder");

    assertEquals(1, events.size());

    var event = events.getFirst();

    assertEquals(Type.AGENT_REGISTERED, event.type());
    assertEquals(agent.id(), event.agent().id());
    assertEquals("alpha", event.agent().name());
    assertEquals("builder", event.agent().role());
    assertNull(event.questionId());
  }

  @Test
  void publishesQuestionLifecycleWithNamesAndExcerpts() {
    var sender = register("sender");
    var recipient = register("recipient");
    var longText = "x".repeat(ConversationService.EXCERPT_LENGTH + 5);

    var requestId = UUID.randomUUID();
    var question = conversations.askQuestion(sender.token(), recipient.id(), requestId, longText);
    conversations.askQuestion(sender.token(), recipient.id(), requestId, longText);
    conversations.answerQuestion(recipient.token(), question.id(), "ok");
    conversations.answerQuestion(recipient.token(), question.id(), "ok");

    var asked = only(Type.QUESTION_ASKED);

    assertEquals(question.id(), asked.questionId());
    assertEquals("sender", asked.from().name());
    assertEquals(recipient.id(), asked.to().id());
    assertNull(asked.from().role());
    assertEquals(longText.length(), asked.textLength());
    assertEquals(ConversationService.EXCERPT_LENGTH, asked.excerpt().length());
    assertTrue(asked.truncated());
    assertEquals(question.expiresAt(), asked.expiresAt());

    var answered = only(Type.QUESTION_ANSWERED);

    assertEquals(sender.id(), answered.from().id());
    assertEquals(recipient.id(), answered.to().id());
    assertEquals("ok", answered.excerpt());
    assertFalse(answered.truncated());
    assertNotNull(answered.retainedUntil());

    var cancellable =
        conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "later");
    conversations.cancelQuestion(sender.token(), cancellable.id());

    var cancelled = only(Type.QUESTION_CANCELLED);

    assertEquals(cancellable.id(), cancelled.questionId());
    assertEquals("sender", cancelled.from().name());
    assertEquals("recipient", cancelled.to().name());
  }

  @Test
  void publishesExpiryWithStatusAndAgentRemovalWithCounts() {
    var sender = register("sender");
    var recipient = register("recipient");
    var bystander = register("bystander");

    var pending = conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "p");
    var answered =
        conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "a");
    clock.advance(Duration.ofMinutes(1));
    conversations.answerQuestion(recipient.token(), answered.id(), "done");

    // The pending question is due; the answer is retained one more minute.
    clock.advance(eviction.questionTimeout().minusMinutes(1));
    conversations.pollUpdates(sender.token(), null);
    conversations.pollUpdates(recipient.token(), null);
    conversations.pollUpdates(bystander.token(), null);
    conversations.removeExpiredQuestions();

    var expired = of(Type.QUESTION_EXPIRED);

    assertEquals(1, expired.size());
    assertEquals(pending.id(), expired.getFirst().questionId());
    assertEquals(QuestionStatus.PENDING, expired.getFirst().status());

    clock.advance(eviction.answerRetention());
    conversations.pollUpdates(sender.token(), null);
    conversations.pollUpdates(recipient.token(), null);
    conversations.removeExpiredQuestions();

    assertEquals(QuestionStatus.ANSWERED, of(Type.QUESTION_EXPIRED).getLast().status());

    conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "one");
    conversations.askQuestion(recipient.token(), sender.id(), UUID.randomUUID(), "two");
    conversations.askQuestion(bystander.token(), recipient.id(), UUID.randomUUID(), "three");

    conversations.unregister(sender.token());

    var unregistered = only(Type.AGENT_UNREGISTERED);

    assertEquals(sender.id(), unregistered.agent().id());
    assertEquals("role", unregistered.agent().role());
    assertEquals(2, unregistered.removedQuestions());

    clock.advance(eviction.agentIdleTimeout());
    conversations.evictIdleAgents();

    var evicted =
        of(Type.AGENT_EVICTED).stream()
            .collect(Collectors.toMap(event -> event.agent().name(), AdminEvent::removedQuestions));

    assertEquals(Map.of("recipient", 1, "bystander", 1), evicted);
  }

  @Test
  void adminViewsListAllConversationsWithoutTokens() {
    var sender = register("sender");
    var recipient = register("recipient");
    var other = register("other");

    var first = conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "1");
    clock.advance(Duration.ofSeconds(1));
    var second = conversations.askQuestion(other.token(), recipient.id(), UUID.randomUUID(), "2");
    clock.advance(Duration.ofMinutes(1));
    conversations.answerQuestion(recipient.token(), first.id(), "answer");

    var all = conversations.listQuestionsForAdmin(null, null, null);

    assertEquals(
        List.of(second.id(), first.id()), all.stream().map(AdminQuestionSummary::id).toList());
    assertEquals(QuestionStatus.ANSWERED, all.getLast().status());
    assertEquals("answer", all.getLast().answer().excerpt());
    assertNull(all.getFirst().answer());

    assertEquals(
        List.of(second.id()),
        conversations.listQuestionsForAdmin(other.id(), null, null).stream()
            .map(AdminQuestionSummary::id)
            .toList());
    assertEquals(
        List.of(first.id()),
        conversations.listQuestionsForAdmin(null, recipient.id(), QuestionStatus.ANSWERED).stream()
            .map(AdminQuestionSummary::id)
            .toList());
    assertTrue(conversations.listQuestionsForAdmin(null, sender.id(), null).isEmpty());

    var detail = conversations.findQuestionForAdmin(first.id()).orElseThrow();

    assertEquals("1", detail.text());
    assertEquals("answer", detail.answer().text());
    assertEquals("role", detail.from().role());
    assertTrue(conversations.findQuestionForAdmin(UUID.randomUUID()).isEmpty());

    var counts = conversations.countsForAdmin();

    assertEquals(2, counts.questions());
    assertEquals(1, counts.pending());
    assertEquals(1, counts.answered());
    assertEquals(1, counts.highestPerSender());

    // The pending second question is due; the first question's answer is still retained.
    clock.advance(eviction.questionTimeout().minusSeconds(30));

    assertTrue(conversations.findQuestionForAdmin(second.id()).isEmpty());
    assertEquals(
        List.of(first.id()),
        conversations.listQuestionsForAdmin(null, null, null).stream()
            .map(AdminQuestionSummary::id)
            .toList());
    // Expired entries still count until cleanup, as the capacity limits do.
    assertEquals(2, conversations.countsForAdmin().questions());
  }

  @Test
  void adminRemovalsPublishEventsMarkedByAdmin() {
    var sender = register("sender");
    var recipient = register("recipient");
    var question =
        conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "q");
    conversations.askQuestion(recipient.token(), sender.id(), UUID.randomUUID(), "r");

    assertTrue(conversations.removeQuestionForAdmin(question.id()));
    assertFalse(conversations.removeQuestionForAdmin(question.id()));

    var cancelled = only(Type.QUESTION_CANCELLED);

    assertEquals(AdminEvent.BY_ADMIN, cancelled.by());
    assertEquals(sender.id(), cancelled.from().id());

    assertTrue(conversations.removeAgentForAdmin(sender.id()));
    assertFalse(conversations.removeAgentForAdmin(sender.id()));
    assertFalse(conversations.removeAgentForAdmin(null));

    var removed = only(Type.AGENT_UNREGISTERED);

    assertEquals(AdminEvent.BY_ADMIN, removed.by());
    assertEquals(1, removed.removedQuestions());
    assertThrows(
        IllegalArgumentException.class, () -> conversations.pollUpdates(sender.token(), null));
    assertTrue(conversations.listQuestionsForAdmin(null, null, null).isEmpty());

    conversations.unregister(recipient.token());

    assertNull(of(Type.AGENT_UNREGISTERED).getLast().by());
  }

  @Test
  void broadcasterNumbersEventsInOrder() {
    var broadcaster = new AdminEventBroadcaster(clock);

    try {
      assertEquals(0, broadcaster.currentSequence());

      broadcaster.publish(AdminEvent.builder().type(Type.AGENT_REGISTERED).build());
      broadcaster.publish(AdminEvent.builder().type(Type.AGENT_EVICTED).build());

      assertEquals(2, broadcaster.currentSequence());
      assertEquals(clock.instant(), broadcaster.getStartedAt());
      assertNotNull(broadcaster.getRunId());
    } finally {
      broadcaster.destroy();
    }
  }

  private Registration register(String name) {
    return registry.register(UUID.randomUUID(), name, "role");
  }

  private List<AdminEvent> of(Type type) {
    return events.stream().filter(event -> event.type() == type).toList();
  }

  private AdminEvent only(Type type) {
    var matching = of(type);

    assertEquals(1, matching.size(), matching.toString());

    return matching.getFirst();
  }
}
