package com.vulinh.service;

import static org.junit.jupiter.api.Assertions.*;

import module java.base;

import com.vulinh.MutableClock;
import com.vulinh.config.McpProperties;
import com.vulinh.data.Registration;
import com.vulinh.data.admin.AdminAgent;
import org.junit.jupiter.api.Test;

class AdminServiceTest {

  private final MutableClock clock = MutableClock.startingAt("2026-01-01T00:00:00Z");

  @Test
  void countsPendingQuestionsPerAgentAndReportsEviction() {
    var service = new Fixture(McpProperties.builder().build());
    var alpha = service.register("alpha");
    var beta = service.register("beta");

    service.ask(alpha, beta);
    service.ask(alpha, beta);
    var answered = service.ask(beta, alpha);
    service.conversations.answerQuestion(alpha.token(), answered, "done");

    var agents = service.agents();
    var idleTimeout = McpProperties.Eviction.builder().build().agentIdleTimeout();

    assertEquals(2, agents.get(alpha.id()).pendingOutgoing());
    assertEquals(0, agents.get(alpha.id()).pendingIncoming());
    assertEquals(2, agents.get(beta.id()).pendingIncoming());
    assertEquals(0, agents.get(beta.id()).pendingOutgoing());
    assertEquals(
        agents.get(alpha.id()).lastActivity().plus(idleTimeout), agents.get(alpha.id()).evictsAt());

    // Expired questions no longer count.
    clock.advance(McpProperties.Eviction.builder().build().questionTimeout());

    assertEquals(0, service.agents().get(beta.id()).pendingIncoming());
  }

  @Test
  void hasNoEvictionTimeWhenCleanupIsDisabled() {
    var service =
        new Fixture(
            McpProperties.builder()
                .eviction(McpProperties.Eviction.builder().enabled(false).build())
                .build());
    var alpha = service.register("alpha");

    assertNull(service.agents().get(alpha.id()).evictsAt());
  }

  @Test
  void roundsDurationsUpToWholeSeconds() {
    assertEquals(1, AdminService.seconds(Duration.ofMillis(500)));
    assertEquals(2, AdminService.seconds(Duration.ofMillis(1001)));
    assertEquals(30, AdminService.seconds(Duration.ofSeconds(30)));
  }

  private final class Fixture {

    private final AgentRegistry registry;
    private final ConversationService conversations;
    private final AdminService admin;

    private Fixture(McpProperties properties) {
      registry = new AgentRegistry(properties, clock);
      conversations = new ConversationService(properties, registry, clock, 3, AdminEventSink.NONE);
      // The MCP server properties and banner are used only by stats().
      admin =
          new AdminService(
              registry,
              conversations,
              new AdminEventBroadcaster(clock),
              properties,
              null,
              null,
              clock);
    }

    private Registration register(String name) {
      return registry.register(UUID.randomUUID(), name, "role");
    }

    private UUID ask(Registration from, Registration to) {
      return conversations.askQuestion(from.token(), to.id(), UUID.randomUUID(), "question").id();
    }

    private Map<UUID, AdminAgent> agents() {
      return admin.agents().items().stream()
          .collect(Collectors.toMap(AdminAgent::id, Function.identity()));
    }
  }
}
