package com.vulinh.service;

import static org.junit.jupiter.api.Assertions.*;

import module java.base;

import com.vulinh.MutableClock;
import com.vulinh.config.McpProperties;
import com.vulinh.config.McpProperties.Eviction;
import com.vulinh.data.Agent;
import com.vulinh.data.QuestionHeader;
import com.vulinh.data.Registration;
import org.junit.jupiter.api.Test;

class CoordinationEvictionTest {

  private final MutableClock clock = MutableClock.startingAt("2026-01-01T00:00:00Z");
  private AgentRegistry registry;
  private ConversationService conversations;

  CoordinationEvictionTest() {
    use(Eviction.builder().build());
  }

  @Test
  void configuredTimeoutsControlExpirationIndependently() {
    use(
        Eviction.builder()
            .questionTimeout(Duration.ofSeconds(45))
            .agentIdleTimeout(Duration.ofMinutes(2))
            .build());

    var sender = register("sender");
    var recipient = register("recipient");
    var question =
        conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "hello");

    clock.advance(Duration.ofSeconds(44));
    assertEquals(1, incoming(recipient).size());
    clock.advance(Duration.ofSeconds(1));
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.getAnswer(sender.token(), question.id()));
    conversations.evictIdleAgents();
    assertEquals(2, registry.listAgents().size());
    clock.advance(Duration.ofSeconds(119));
    conversations.evictIdleAgents();
    assertEquals(List.of(sender.id()), agentIds());
    clock.advance(Duration.ofSeconds(1));
    conversations.evictIdleAgents();
    assertTrue(registry.listAgents().isEmpty());
  }

  @Test
  void evictsAtTenMinutesAndReleasesRegistrationNameAndToken() {
    var requestId = UUID.fromString("655a5f3f-eafc-52ee-8b83-70252c149cb1");
    var original = registry.register(requestId, "agent", "role");

    clock.advance(Duration.ofMinutes(10).minusMillis(1));
    conversations.evictExpiredEntries();
    assertEquals(List.of(original.id()), agentIds());
    clock.advance(Duration.ofMillis(1));
    conversations.evictExpiredEntries();
    assertTrue(registry.listAgents().isEmpty());

    var replacement = registry.register(requestId, "agent", "role");

    assertEquals(original.name(), replacement.name());
    assertNotEquals(original.id(), replacement.id());
    assertThrows(
        IllegalArgumentException.class, () -> conversations.pollUpdates(original.token(), null));
  }

  @Test
  void pollingKeepsCallerAliveButReceivingDoesNotKeepRecipientAlive() {
    var sender = register("sender");
    var recipient = register("recipient");

    clock.advance(Duration.ofMinutes(9));

    var question =
        conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "hello");

    clock.advance(Duration.ofMinutes(1));
    conversations.getAnswer(sender.token(), question.id());
    conversations.evictExpiredEntries();
    assertEquals(List.of(sender.id()), agentIds());
    assertEquals(clock.instant(), registry.listAgents().getFirst().lastActivity());
    clock.advance(Duration.ofMinutes(9));
    conversations.pollUpdates(sender.token(), null);
    conversations.evictExpiredEntries();
    assertEquals(List.of(sender.id()), agentIds());
    assertEquals(clock.instant(), registry.listAgents().getFirst().lastActivity());
  }

  @Test
  void agentEvictionRemovesIncomingAndOutgoingConversationsButPreservesUnrelatedOnes() {
    var idle = register("idle");
    var active = register("active");
    var outgoing = conversations.askQuestion(idle.token(), active.id(), UUID.randomUUID(), "out");
    conversations.answerQuestion(active.token(), outgoing.id(), "outgoing answer");
    var incoming = conversations.askQuestion(active.token(), idle.id(), UUID.randomUUID(), "in");
    conversations.answerQuestion(idle.token(), incoming.id(), "incoming answer");

    clock.advance(Duration.ofMinutes(9));

    var pendingRequest = UUID.randomUUID();
    var pending =
        conversations.askQuestion(active.token(), idle.id(), pendingRequest, "fresh pending");
    var retained =
        conversations.askQuestion(active.token(), active.id(), UUID.randomUUID(), "retained");
    conversations.answerQuestion(active.token(), retained.id(), "retained answer");
    var retainedPending =
        conversations.askQuestion(active.token(), active.id(), UUID.randomUUID(), "pending");

    clock.advance(Duration.ofMinutes(1));
    conversations.evictExpiredEntries();

    assertEquals(List.of(active.id()), agentIds());
    assertEquals(
        List.of(retainedPending.id()), incoming(active).stream().map(QuestionHeader::id).toList());

    for (var removed : List.of(incoming, outgoing, pending)) {
      var error =
          assertThrows(
              IllegalArgumentException.class,
              () -> conversations.getAnswer(active.token(), removed.id()));
      assertEquals("Unknown question: " + removed.id(), error.getMessage());
    }

    assertEquals(
        "retained answer",
        conversations.getAnswer(active.token(), retained.id()).getFirst().text());
    assertNotNull(
        conversations.askQuestion(active.token(), active.id(), pendingRequest, "new recipient"));
    conversations.evictExpiredEntries();
    assertEquals(
        "retained answer",
        conversations.getAnswer(active.token(), retained.id()).getFirst().text());
  }

  @Test
  void registrationRetryAndAnswerRefreshActivity() {
    var senderRequest = UUID.fromString("f6eb1c55-a35d-5ab9-a565-742fe318019b");
    var sender = registry.register(senderRequest, "sender", "role");
    var recipient = register("recipient");
    var question =
        conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "hello");

    clock.advance(Duration.ofMinutes(9));

    var refreshed = registry.register(senderRequest, "sender", "role");

    assertEquals(sender.id(), refreshed.id());
    assertEquals(clock.instant(), refreshed.lastActivity());
    assertEquals(
        refreshed.lastActivity(),
        registry.listAgents().stream()
            .filter(agent -> agent.id().equals(sender.id()))
            .findFirst()
            .orElseThrow()
            .lastActivity());

    conversations.answerQuestion(recipient.token(), question.id(), "hi");
    clock.advance(Duration.ofMinutes(1));
    conversations.evictExpiredEntries();

    assertEquals(2, registry.listAgents().size());
    assertEquals("hi", conversations.getAnswer(sender.token(), question.id()).getFirst().text());
  }

  @Test
  void expiresQuestionsAtDeadlineWithoutWaitingForCleanupOrExtendingOnRetry() {
    var sender = register("sender");
    var recipient = register("recipient");
    var request = UUID.randomUUID();
    var question = conversations.askQuestion(sender.token(), recipient.id(), request, "hello");

    clock.advance(Duration.ofMinutes(10).minusMillis(1));
    assertEquals(
        question, conversations.askQuestion(sender.token(), recipient.id(), request, "hello"));
    assertEquals(1, incoming(recipient).size());
    clock.advance(Duration.ofMillis(1));
    assertTrue(incoming(recipient).isEmpty());
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.askQuestion(sender.token(), recipient.id(), request, "hello"));
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.getAnswer(sender.token(), question.id()));
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.answerQuestion(recipient.token(), question.id(), "late"));
    conversations.evictExpiredEntries();
    assertNotEquals(
        question.id(),
        conversations.askQuestion(sender.token(), recipient.id(), request, "hello").id());
  }

  @Test
  void answeredConversationsExpireAfterRetentionAndReleaseCapacity() {
    use(Eviction.builder().answerRetention(Duration.ofMinutes(3)).build());

    var sender = register("sender");
    var recipient = register("recipient");
    var request = UUID.randomUUID();
    var question = conversations.askQuestion(sender.token(), recipient.id(), request, "hello");

    clock.advance(Duration.ofMinutes(9));

    var answer = conversations.answerQuestion(recipient.token(), question.id(), "hi");

    assertEquals(clock.instant().plus(Duration.ofMinutes(3)), answer.retainedUntil());
    clock.advance(Duration.ofMinutes(3).minusMillis(1));
    assertEquals("hi", conversations.getAnswer(sender.token(), question.id()).getFirst().text());
    assertEquals(
        "hi", conversations.pollUpdates(sender.token(), null).answered().getFirst().excerpt());
    assertEquals(answer, conversations.answerQuestion(recipient.token(), question.id(), "hi"));
    clock.advance(Duration.ofMillis(1));
    assertTrue(conversations.pollUpdates(sender.token(), null).answered().isEmpty());
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.getAnswer(sender.token(), question.id()));
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.askQuestion(sender.token(), recipient.id(), request, "hello"));

    conversations.removeExpiredQuestions();

    assertNotEquals(
        question.id(),
        conversations.askQuestion(sender.token(), recipient.id(), request, "hello").id());
  }

  @Test
  void cleanupReclaimsQuestionCapacityAndRetainsAnsweredConversations() {
    use(Eviction.builder().answerRetention(Duration.ofHours(1)).build());

    var recipient = register("recipient");
    var senders = new ArrayList<Registration>();

    for (int index = 0; index < ConversationService.MAX_ENTRIES; index++) {
      if (index % ConversationService.MAX_QUESTIONS_PER_SENDER == 0) {
        senders.add(register("sender"));
      }

      conversations.askQuestion(
          senders.getLast().token(), recipient.id(), UUID.randomUUID(), "pending");
    }

    var sender = senders.getFirst();
    var answered = incoming(recipient).getFirst();
    conversations.answerQuestion(recipient.token(), answered.id(), "saved");

    var fresh = register("fresh");

    assertThrows(
        IllegalStateException.class,
        () -> conversations.askQuestion(fresh.token(), recipient.id(), UUID.randomUUID(), "x"));
    clock.advance(Duration.ofMinutes(10));
    senders.forEach(each -> conversations.pollUpdates(each.token(), null));
    conversations.pollUpdates(recipient.token(), null);
    conversations.pollUpdates(fresh.token(), null);
    assertThrows(
        IllegalStateException.class,
        () -> conversations.askQuestion(fresh.token(), recipient.id(), UUID.randomUUID(), "x"));
    conversations.evictExpiredEntries();
    assertEquals("saved", conversations.getAnswer(sender.token(), answered.id()).getFirst().text());
    assertNotNull(
        conversations.askQuestion(fresh.token(), recipient.id(), UUID.randomUUID(), "space"));
  }

  private void use(Eviction eviction) {
    var properties = McpProperties.builder().eviction(eviction).build();

    registry = new AgentRegistry(properties, clock);
    conversations = new ConversationService(properties, registry, clock);
  }

  private Registration register(String name) {
    return registry.register(UUID.randomUUID(), name, "role");
  }

  private List<QuestionHeader> incoming(Registration agent) {
    return conversations.pollUpdates(agent.token(), null).incoming();
  }

  private List<UUID> agentIds() {
    return registry.listAgents().stream().map(Agent::id).toList();
  }
}
