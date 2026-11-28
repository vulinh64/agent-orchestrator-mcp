package com.vulinh;

import static org.junit.jupiter.api.Assertions.*;

import module java.base;

import com.vulinh.config.McpEvictionProperties;
import com.vulinh.data.Agent;
import com.vulinh.data.AnswerHeader;
import com.vulinh.data.PendingQuestion;
import com.vulinh.data.QuestionHeader;
import com.vulinh.data.Registration;
import com.vulinh.data.SentQuestion;
import com.vulinh.service.AgentRegistry;
import com.vulinh.service.ConversationService;
import com.vulinh.utils.TextUtils;
import org.junit.jupiter.api.Test;

class CoordinationServiceTest {

  private final MutableClock clock = MutableClock.startingAt("2026-01-01T00:00:00Z");
  private final McpEvictionProperties properties = McpEvictionProperties.builder().build();
  private final AgentRegistry registry = new AgentRegistry(properties, clock);
  private final ConversationService conversations =
      new ConversationService(properties, registry, clock, RUN_ID);

  private static final long RUN_ID = 7;

  @Test
  void concurrentQuestionRetriesAndAnswersRemainAtomic() throws Exception {
    var sender = register("sender");
    var recipient = register("recipient");
    var requestId = UUID.randomUUID();

    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Callable<UUID>> asks =
          IntStream.range(0, 100)
              .mapToObj(
                  _ ->
                      (Callable<UUID>)
                          () ->
                              conversations
                                  .askQuestion(
                                      sender.token(), recipient.id(), requestId, "contract?")
                                  .id())
              .toList();

      var ids = new HashSet<UUID>();

      for (var result : executor.invokeAll(asks)) {
        ids.add(result.get(5, TimeUnit.SECONDS));
      }

      assertEquals(1, ids.size());

      var questionId = ids.iterator().next();

      List<Callable<Boolean>> answers =
          IntStream.range(0, 100)
              .mapToObj(
                  index ->
                      (Callable<Boolean>)
                          () -> {
                            try {
                              conversations.answerQuestion(
                                  recipient.token(), questionId, "answer %d".formatted(index));

                              return true;
                            } catch (IllegalArgumentException exception) {
                              assertEquals(
                                  "Question already has a different answer",
                                  exception.getMessage());

                              return false;
                            }
                          })
              .toList();

      int accepted = 0;

      for (var result : executor.invokeAll(answers)) {
        if (result.get(5, TimeUnit.SECONDS)) accepted++;
      }

      assertEquals(1, accepted);
      assertEquals(1, conversations.getAnswer(sender.token(), questionId).size());
      assertTrue(incoming(recipient).isEmpty());
    }
  }

  @Test
  void registrationPollingAndConversationUpdatesCanRunTogether() throws Exception {
    var sender = register("sender");
    var recipient = register("recipient");

    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Callable<Void>> tasks =
          IntStream.range(0, 128)
              .mapToObj(
                  index ->
                      (Callable<Void>)
                          () -> {
                            registry.register(UUID.randomUUID(), "agent", "role");

                            assertFalse(registry.listAgents().isEmpty());

                            var question =
                                conversations.askQuestion(
                                    sender.token(),
                                    recipient.id(),
                                    new UUID(0, index),
                                    "contract?");

                            conversations.pollUpdates(recipient.token(), null);

                            assertTrue(
                                conversations.getAnswer(sender.token(), question.id()).isEmpty());

                            conversations.answerQuestion(
                                recipient.token(), question.id(), "contract");

                            assertEquals(
                                "contract",
                                conversations
                                    .getAnswer(sender.token(), question.id())
                                    .getFirst()
                                    .text());

                            return null;
                          })
              .toList();

      for (var result : executor.invokeAll(tasks)) {
        result.get(5, TimeUnit.SECONDS);
      }
    }

    assertEquals(130, registry.listAgents().size());
    assertTrue(incoming(recipient).isEmpty());
  }

  @Test
  void recordsNormalizeNamesAndRolesAndSupportBuildersAndWithers() {
    UUID id = UUID.randomUUID();

    var agent = Agent.builder().id(id).name("  BACKEND  ").role("  API\t DESIGN\n ").build();

    assertEquals("backend", agent.name());
    assertEquals("api design", agent.role());
    assertEquals("frontend", agent.withName("  FRONTEND ").name());
    assertEquals("ui", agent.withRole(" UI\t").role());
    assertEquals(id, agent.withRole("UI").id());

    var requestId = UUID.fromString("5055c248-d993-5724-aeff-3c785bdeb7fb");
    var registered = registry.register(requestId, " BACKEND ", " API\tDESIGN ");

    assertEquals("backend", registered.name());
    assertEquals("api design", registered.role());
    assertEquals(registered, registry.register(requestId, "backend", "api design"));

    assertEquals(
        "backend~2",
        registry
            .register(UUID.fromString("314e6c61-03ca-59c3-bdb6-18387dbadb02"), "Backend", "API")
            .name());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            registry.register(
                UUID.fromString("b352cda8-e0f7-5685-ad26-0a40640bf9aa"), "other", " "));

    assertNotEquals(
        registered.id(),
        registry
            .register(UUID.fromString("3ffa3ad3-369c-52e0-ac06-8ca10a7cd909"), "frontend", "UI")
            .id());
  }

  @Test
  void exchangeIsImmediateRepeatableAndRestrictedToParticipants() {
    UUID requestId = UUID.randomUUID();

    var frontendRequest = UUID.fromString("142ed418-afe5-5b3d-ba68-05bab26af4b4");
    var frontend = registry.register(frontendRequest, "frontend", "UI");
    var backend =
        registry.register(
            UUID.fromString("7a451844-75f2-5477-934b-8404c35b17bc"), "backend", "API");

    assertEquals(frontend, registry.register(frontendRequest, "frontend", "UI"));

    assertEquals(
        "backend~2",
        registry
            .register(UUID.fromString("9548e386-ccf4-58ff-b652-f0ad7b7ccd48"), "backend", "API")
            .name());

    assertEquals(3, registry.listAgents().size());
    assertTrue(incoming(backend).isEmpty());

    var question =
        conversations.askQuestion(
            frontend.token(), backend.id(), requestId, "What is the response?");

    assertEquals(
        question,
        conversations.askQuestion(
            frontend.token(), backend.id(), requestId, "What is the response?"));
    assertEquals(question.createdAt().plus(Duration.ofMinutes(10)), question.expiresAt());
    assertEquals("What is the response?".length(), question.textLength());

    var header =
        QuestionHeader.builder()
            .id(question.id())
            .from(frontend.id())
            .fromName("frontend")
            .fromRole("ui")
            .textLength("What is the response?".length())
            .excerpt("What is the response?")
            .truncated(false)
            .createdAt(question.createdAt())
            .expiresAt(question.expiresAt())
            .build();

    var pending =
        PendingQuestion.builder()
            .id(question.id())
            .from(frontend.id())
            .fromName("frontend")
            .fromRole("ui")
            .text("What is the response?")
            .expiresAt(question.expiresAt())
            .build();

    assertEquals(List.of(header), incoming(backend));
    assertEquals(List.of(header), incoming(backend));
    assertEquals(pending, conversations.getQuestion(backend.token(), question.id()));
    assertTrue(conversations.getAnswer(frontend.token(), question.id()).isEmpty());

    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.getQuestion(frontend.token(), question.id()));

    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.answerQuestion(frontend.token(), question.id(), "wrong"));

    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.getAnswer(backend.token(), question.id()));

    var answer = conversations.answerQuestion(backend.token(), question.id(), "{id: string}");

    assertEquals(
        answer, conversations.answerQuestion(backend.token(), question.id(), "{id: string}"));
    assertEquals(answer.createdAt().plus(Duration.ofMinutes(10)), answer.retainedUntil());
    assertEquals("{id: string}".length(), answer.textLength());

    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.answerQuestion(backend.token(), question.id(), "different"));

    var answeredError =
        assertThrows(
            IllegalArgumentException.class,
            () -> conversations.getQuestion(backend.token(), question.id()));

    assertTrue(answeredError.getMessage().startsWith("Question already answered"));
    assertTrue(incoming(backend).isEmpty());

    var answered = conversations.pollUpdates(frontend.token(), null).answered();

    assertEquals(
        List.of(
            AnswerHeader.builder()
                .questionId(question.id())
                .from(backend.id())
                .textLength("{id: string}".length())
                .excerpt("{id: string}")
                .truncated(false)
                .createdAt(answer.createdAt())
                .retainedUntil(answer.retainedUntil())
                .build()),
        answered);
    assertEquals(frontend.id(), answer.to());

    var fetched = conversations.getAnswer(frontend.token(), question.id());

    assertEquals(1, fetched.size());
    assertEquals("{id: string}", fetched.getFirst().text());
    assertEquals(answer.createdAt(), fetched.getFirst().createdAt());
    assertEquals(fetched, conversations.getAnswer(frontend.token(), question.id()));
  }

  @Test
  void snapshotsCarryExcerptsAndCursorsReturnOnlyNewerEntries() {
    var sender = register("sender");
    var recipient = register("recipient");

    var empty = conversations.pollUpdates(recipient.token(), null);
    var base = empty.sequence();

    assertEquals(RUN_ID << 32, base);
    assertTrue(empty.incoming().isEmpty());
    assertTrue(empty.answered().isEmpty());

    var first = conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "a");
    var afterFirst = conversations.pollUpdates(recipient.token(), null);

    assertEquals(base + 1, afterFirst.sequence());
    assertEquals(
        List.of(first.id()), afterFirst.incoming().stream().map(QuestionHeader::id).toList());
    assertEquals("a", afterFirst.incoming().getFirst().excerpt());
    assertFalse(afterFirst.incoming().getFirst().truncated());

    var nothingNew = conversations.pollUpdates(recipient.token(), afterFirst.sequence());

    assertEquals(afterFirst.sequence(), nothingNew.sequence());
    assertTrue(nothingNew.incoming().isEmpty());
    assertTrue(nothingNew.answered().isEmpty());

    var second = conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "b");
    var delta = conversations.pollUpdates(recipient.token(), afterFirst.sequence());

    assertEquals(base + 2, delta.sequence());
    assertEquals(List.of(second.id()), delta.incoming().stream().map(QuestionHeader::id).toList());

    var senderCursor = conversations.pollUpdates(sender.token(), null).sequence();
    conversations.answerQuestion(recipient.token(), first.id(), "answer");
    var senderDelta = conversations.pollUpdates(sender.token(), senderCursor);

    assertEquals(
        List.of(first.id()),
        senderDelta.answered().stream().map(AnswerHeader::questionId).toList());
    assertEquals("answer", senderDelta.answered().getFirst().excerpt());
    assertTrue(senderDelta.incoming().isEmpty());
    assertEquals(
        List.of(first.id()),
        conversations.pollUpdates(sender.token(), null).answered().stream()
            .map(AnswerHeader::questionId)
            .toList());
    assertEquals(
        List.of(second.id()), incoming(recipient).stream().map(QuestionHeader::id).toList());

    conversations.cancelQuestion(sender.token(), second.id());

    assertTrue(incoming(recipient).isEmpty());
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.getQuestion(recipient.token(), second.id()));
    assertThrows(
        IllegalArgumentException.class, () -> conversations.pollUpdates(recipient.token(), -1L));
    assertEquals(base + 3, conversations.pollUpdates(recipient.token(), base + 3).sequence());
    assertEquals(base + 3, conversations.pollUpdates(recipient.token(), base).sequence());

    var stale =
        assertThrows(
            IllegalArgumentException.class,
            () -> conversations.pollUpdates(recipient.token(), base + 4));

    assertTrue(stale.getMessage().contains("resync"), stale.getMessage());
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.pollUpdates(recipient.token(), base - 1));
  }

  @Test
  void cursorsFromAnEarlierServerRunAreRejectedAfterRestart() {
    var sender = register("sender");
    var recipient = register("recipient");

    for (int index = 0; index < 50; index++) {
      conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "old");
    }

    var oldCursor = conversations.pollUpdates(recipient.token(), null).sequence();

    // Simulate restarts with fresh state, including one after the host clock stepped backwards;
    // the new run's ID is lower in one case and higher in the other.
    clock.advance(Duration.ofHours(-1));

    for (var newRunId : List.of(RUN_ID - 1, RUN_ID + 1)) {
      var restartedRegistry = new AgentRegistry(properties, clock);
      var restarted = new ConversationService(properties, restartedRegistry, clock, newRunId);
      var newSender = restartedRegistry.register(UUID.randomUUID(), "sender", "role");
      var newRecipient = restartedRegistry.register(UUID.randomUUID(), "recipient", "role");

      for (int index = 0; index < 60; index++) {
        restarted.askQuestion(newSender.token(), newRecipient.id(), UUID.randomUUID(), "new");
      }

      var error =
          assertThrows(
              IllegalArgumentException.class,
              () -> restarted.pollUpdates(newRecipient.token(), oldCursor));

      assertTrue(error.getMessage().contains("resync"), error.getMessage());
      assertEquals(60, restarted.pollUpdates(newRecipient.token(), null).incoming().size());
    }
  }

  @Test
  void runIdsAreRandomAndKeepSequencesWithinTheJavaScriptSafeRange() {
    var agent = register("agent");
    var maxSafeInteger = (1L << 53) - 1;

    for (int index = 0; index < 20; index++) {
      var origin =
          new ConversationService(properties, registry, clock)
              .pollUpdates(agent.token(), null)
              .sequence();

      assertEquals(0, origin & 0xFFFF_FFFFL);
      assertTrue(origin >>> 32 >= 1 && origin >>> 32 < ConversationService.MAX_RUN_ID);
      assertTrue(origin + 0xFFFF_FFFFL <= maxSafeInteger);
    }

    assertThrows(
        IllegalArgumentException.class,
        () -> new ConversationService(properties, registry, clock, 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ConversationService(properties, registry, clock, ConversationService.MAX_RUN_ID));
  }

  @Test
  void durationsAreDescribedInWords() {
    assertEquals("10 minutes", TextUtils.describe(Duration.ofMinutes(10)));
    assertEquals("1 minute 30 seconds", TextUtils.describe(Duration.ofSeconds(90)));
    assertEquals("600 milliseconds", TextUtils.describe(Duration.ofMillis(600)));
    assertEquals("1 day 1 hour", TextUtils.describe(Duration.ofHours(25)));
    assertEquals("1 second 500 microseconds", TextUtils.describe(Duration.ofNanos(1_000_500_000)));
    assertEquals("5 nanoseconds", TextUtils.describe(Duration.ofNanos(5)));
    assertEquals("", TextUtils.excerpt("anything", 0));
  }

  @Test
  void longTextsAreTruncatedInSnapshotsAndFetchedInFull() {
    var sender = register("sender");
    var recipient = register("recipient");
    var limit = ConversationService.EXCERPT_LENGTH;
    var exact = "e".repeat(limit);
    var longText = "q".repeat(limit + 100);

    var exactQuestion =
        conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), exact);
    var longQuestion =
        conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), longText);

    var headers = incoming(recipient);

    assertEquals(exact, headers.get(0).excerpt());
    assertFalse(headers.get(0).truncated());
    assertEquals("q".repeat(limit), headers.get(1).excerpt());
    assertTrue(headers.get(1).truncated());
    assertEquals(limit + 100, headers.get(1).textLength());
    assertEquals(longText, conversations.getQuestion(recipient.token(), longQuestion.id()).text());

    var longAnswer = "a".repeat(limit + 1);

    conversations.answerQuestion(recipient.token(), exactQuestion.id(), longAnswer);

    var answered = conversations.pollUpdates(sender.token(), null).answered().getFirst();

    assertEquals("a".repeat(limit), answered.excerpt());
    assertTrue(answered.truncated());
    assertEquals(
        longAnswer, conversations.getAnswer(sender.token(), exactQuestion.id()).getFirst().text());
  }

  @Test
  void excerptsNeverSplitSurrogatePairs() {
    var emoji = "😀";
    var text = "x".repeat(ConversationService.EXCERPT_LENGTH - 1) + emoji + "tail";
    var excerpt = TextUtils.excerpt(text, ConversationService.EXCERPT_LENGTH);

    assertEquals("x".repeat(ConversationService.EXCERPT_LENGTH - 1), excerpt);
    assertEquals("short", TextUtils.excerpt("short", ConversationService.EXCERPT_LENGTH));
    assertEquals(
        "x".repeat(ConversationService.EXCERPT_LENGTH - 2) + emoji,
        TextUtils.excerpt(
            "x".repeat(ConversationService.EXCERPT_LENGTH - 2) + emoji + "tail",
            ConversationService.EXCERPT_LENGTH));
  }

  @Test
  void tokensAuthenticateCallersButPublicIdsDoNot() {
    var requestId = UUID.randomUUID();
    var agent = registry.register(requestId, "agent", "role");

    assertNotEquals(agent.id(), agent.token());
    assertEquals(agent.token(), registry.register(requestId, "agent", "role").token());

    var error =
        assertThrows(
            IllegalArgumentException.class, () -> conversations.pollUpdates(agent.id(), null));

    assertTrue(error.getMessage().startsWith("Unknown agent token"), error.getMessage());
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.askQuestion(agent.id(), agent.id(), UUID.randomUUID(), "hello"));
    assertEquals(
        "token must be a UUID",
        assertThrows(IllegalArgumentException.class, () -> conversations.pollUpdates(null, null))
            .getMessage());
    assertTrue(incoming(agent).isEmpty());
  }

  @Test
  void nullRegistrationRequestIdDoesNotCreateAnAgent() {
    var error =
        assertThrows(
            IllegalArgumentException.class, () -> registry.register(null, "agent", "role"));

    assertEquals("requestId must be a UUID", error.getMessage());
    assertTrue(registry.listAgents().isEmpty());
  }

  @Test
  void suffixedNamesStayWithinTheLengthLimitAndRetriesMatchTheRequestedName() {
    var longName = "a".repeat(AgentRegistry.MAX_NAME_LENGTH);

    assertEquals(longName, registry.register(UUID.randomUUID(), longName, "role").name());

    var retryRequest = UUID.randomUUID();
    var suffixed = registry.register(retryRequest, longName, "role");

    assertEquals(AgentRegistry.MAX_NAME_LENGTH, suffixed.name().length());
    assertTrue(suffixed.name().endsWith("~2"), suffixed.name());
    assertEquals(suffixed, registry.register(retryRequest, longName.toUpperCase(), "role"));
    assertThrows(
        IllegalArgumentException.class, () -> registry.register(retryRequest, "a", "role"));

    var spaced = " ".repeat(100) + "b".repeat(AgentRegistry.MAX_NAME_LENGTH) + " ".repeat(100);

    assertEquals(
        "b".repeat(AgentRegistry.MAX_NAME_LENGTH),
        registry.register(UUID.randomUUID(), spaced, "role").name());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            registry.register(
                UUID.randomUUID(), "c".repeat(AgentRegistry.MAX_NAME_LENGTH + 1), "role"));
  }

  @Test
  void invalidRequestsDoNotCreateEntries() {
    UUID requestId = UUID.randomUUID();

    var agent =
        registry.register(UUID.fromString("d720e32d-4765-5177-b65b-42dd7f6e6445"), "a", "role");

    assertThrows(
        IllegalArgumentException.class,
        () ->
            registry.register(
                UUID.fromString("d720e32d-4765-5177-b65b-42dd7f6e6445"), "a", "changed"));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            registry.register(
                UUID.fromString("8b58a5a7-5d36-58ee-8fa4-1bd2be8f0998"), " ", "role"));

    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.askQuestion(agent.token(), UUID.randomUUID(), requestId, "hello"));

    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.askQuestion(agent.token(), agent.id(), requestId, "x".repeat(32769)));

    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.getAnswer(agent.token(), UUID.randomUUID()));

    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.getQuestion(agent.token(), UUID.randomUUID()));

    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.askQuestion(agent.token(), agent.id(), null, "hello"));

    conversations.askQuestion(agent.token(), agent.id(), requestId, "hello");

    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.askQuestion(agent.token(), agent.id(), requestId, "changed"));

    assertEquals(1, incoming(agent).size());
  }

  @Test
  void agentLimitIsAtomicUnderConcurrentRegistration() throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Callable<Boolean>> tasks =
          IntStream.range(0, 300)
              .mapToObj(
                  _ ->
                      (Callable<Boolean>)
                          () -> {
                            try {
                              registry.register(UUID.randomUUID(), "agent", "role");

                              return true;
                            } catch (IllegalStateException _) {
                              return false;
                            }
                          })
              .toList();

      int successes = 0;

      for (var result : executor.invokeAll(tasks)) {
        if (result.get()) successes++;
      }

      assertEquals(AgentRegistry.MAX_AGENTS, successes);
      assertEquals(
          AgentRegistry.MAX_AGENTS,
          registry.listAgents().stream().map(Agent::name).distinct().count());
    }
  }

  @Test
  void perSenderLimitLeavesCapacityForOtherAgents() {
    var busy = register("busy");
    var other = register("other");

    for (int index = 0; index < ConversationService.MAX_QUESTIONS_PER_SENDER; index++) {
      conversations.askQuestion(busy.token(), other.id(), new UUID(0, index), "hello");
    }

    var error =
        assertThrows(
            IllegalStateException.class,
            () -> conversations.askQuestion(busy.token(), other.id(), UUID.randomUUID(), "more"));

    assertTrue(error.getMessage().startsWith("Per-agent question limit"), error.getMessage());
    assertNotNull(conversations.askQuestion(other.token(), busy.id(), UUID.randomUUID(), "hi"));

    var first = conversations.askQuestion(busy.token(), other.id(), new UUID(0, 0), "hello");

    conversations.cancelQuestion(busy.token(), first.id());

    assertNotNull(conversations.askQuestion(busy.token(), other.id(), UUID.randomUUID(), "more"));
  }

  @Test
  void questionLimitStillAllowsAnswersAndRetries() {
    var recipient = register("recipient");
    var senders = new ArrayList<Registration>();
    SentQuestion first = null;

    for (int index = 0; index < ConversationService.MAX_ENTRIES; index++) {
      if (index % ConversationService.MAX_QUESTIONS_PER_SENDER == 0) {
        senders.add(register("sender"));
      }

      var question =
          conversations.askQuestion(
              senders.getLast().token(), recipient.id(), new UUID(0, index), "hello");

      if (index == 0) {
        first = question;
      }
    }

    var fresh = register("fresh");

    assertThrows(
        IllegalStateException.class,
        () -> conversations.askQuestion(fresh.token(), recipient.id(), UUID.randomUUID(), "x"));

    assertEquals(ConversationService.MAX_ENTRIES, incoming(recipient).size());
    assertEquals(
        first,
        conversations.askQuestion(
            senders.getFirst().token(), recipient.id(), new UUID(0, 0), "hello"));

    for (var question : incoming(recipient)) {
      conversations.answerQuestion(recipient.token(), question.id(), "answer");
    }

    assertEquals(
        "answer".length(),
        conversations.answerQuestion(recipient.token(), first.id(), "answer").textLength());
    assertTrue(incoming(recipient).isEmpty());
  }

  @Test
  void cancelQuestionRemovesTheConversationAndFreesTheRequestId() {
    var sender = register("sender");
    var recipient = register("recipient");
    var requestId = UUID.randomUUID();
    var question = conversations.askQuestion(sender.token(), recipient.id(), requestId, "hello");

    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.cancelQuestion(recipient.token(), question.id()));

    conversations.answerQuestion(recipient.token(), question.id(), "hi");

    assertEquals(question, conversations.cancelQuestion(sender.token(), question.id()));
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.getAnswer(sender.token(), question.id()));
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.cancelQuestion(sender.token(), question.id()));

    var replacement =
        conversations.askQuestion(sender.token(), recipient.id(), requestId, "changed");

    assertNotEquals(question.id(), replacement.id());
    assertEquals(
        List.of(replacement.id()), incoming(recipient).stream().map(QuestionHeader::id).toList());
  }

  @Test
  void unregisterRemovesTheAgentTokenNameAndConversations() {
    var requestId = UUID.randomUUID();
    var leaving = registry.register(requestId, "leaving", "role");
    var staying = register("staying");
    var outgoing =
        conversations.askQuestion(leaving.token(), staying.id(), UUID.randomUUID(), "out");
    var incoming =
        conversations.askQuestion(staying.token(), leaving.id(), UUID.randomUUID(), "in");

    assertEquals(leaving.id(), conversations.unregister(leaving.token()).id());
    assertEquals(List.of(staying.id()), registry.listAgents().stream().map(Agent::id).toList());
    assertThrows(
        IllegalArgumentException.class, () -> conversations.pollUpdates(leaving.token(), null));
    assertThrows(IllegalArgumentException.class, () -> conversations.unregister(leaving.token()));
    assertTrue(incoming(staying).isEmpty());
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.getAnswer(staying.token(), incoming.id()));
    assertThrows(
        IllegalArgumentException.class,
        () -> conversations.answerQuestion(staying.token(), outgoing.id(), "late"));

    var again = registry.register(requestId, "leaving", "role");

    assertEquals("leaving", again.name());
    assertNotEquals(leaving.id(), again.id());
    assertNotEquals(leaving.token(), again.token());
  }

  private Registration register(String name) {
    return registry.register(UUID.randomUUID(), name, "role");
  }

  private List<QuestionHeader> incoming(Registration agent) {
    return conversations.pollUpdates(agent.token(), null).incoming();
  }
}
