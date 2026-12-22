package com.vulinh;

import static org.junit.jupiter.api.Assertions.*;

import module java.base;
import module java.net.http;

import com.vulinh.data.Registration;
import com.vulinh.service.AdminEventBroadcaster;
import com.vulinh.service.AgentRegistry;
import com.vulinh.service.ConversationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// Heartbeats are slowed down so stream assertions see only the events they trigger.
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "mcp.admin.token=" + AdminApiTest.TOKEN,
      "mcp.admin.heartbeat-interval=1h",
      "mcp.eviction.agent-idle-timeout=10m"
    })
class AdminApiTest {

  static final String TOKEN = "test-admin-token";

  @LocalServerPort private int port;
  @Autowired private JsonMapper mapper;
  @Autowired private AgentRegistry registry;
  @Autowired private ConversationService conversations;
  @Autowired private AdminEventBroadcaster broadcaster;

  @Test
  void rejectsMissingOrWrongTokens() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      for (var authorization : Arrays.asList(null, "Bearer wrong", "Basic " + TOKEN, TOKEN)) {
        var builder = request("/api/admin/agents");

        if (authorization != null) {
          builder.header("Authorization", authorization);
        }

        var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());

        assertEquals(401, response.statusCode(), authorization);
        assertEquals("Bearer", response.headers().firstValue("WWW-Authenticate").orElseThrow());
        assertEquals("unauthorized", json(response).path("error").stringValue());
        assertFalse(json(response).path("message").stringValue().contains(TOKEN));
      }

      // The event stream accepts no token in the query string.
      var query = get(client, "/api/admin/events?access_token=" + TOKEN, null);

      assertEquals(401, query.statusCode());

      // Filter rejections go through Spring's exception resolver and stay JSON even when the
      // client accepts only an event stream.
      var stream =
          client.send(
              request("/api/admin/events").header("Accept", "text/event-stream").build(),
              HttpResponse.BodyHandlers.ofString());

      assertEquals(401, stream.statusCode());
      assertTrue(
          stream.headers().firstValue("Content-Type").orElseThrow().startsWith("application/json"));
      assertEquals("Bearer", stream.headers().firstValue("WWW-Authenticate").orElseThrow());
      assertEquals("unauthorized", json(stream).path("error").stringValue());
      assertEquals("Missing or invalid admin token", json(stream).path("message").stringValue());
    }
  }

  @Test
  void listsAgentsAndConversationsWithoutSecrets() throws Exception {
    var sender = register("api-sender");
    var recipient = register("api-recipient");
    var asked =
        conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "contract?");
    var answered =
        conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "shape?");
    conversations.answerQuestion(recipient.token(), answered.id(), "json");

    try (var client = HttpClient.newHttpClient()) {
      var agentsResponse = get(client, "/api/admin/agents", TOKEN);

      assertEquals(200, agentsResponse.statusCode());
      assertNoSecrets(agentsResponse.body(), sender, recipient);

      var agents = json(agentsResponse);
      var senderNode = findById(agents.path("items"), sender.id());

      assertEquals("api-sender", senderNode.path("name").stringValue());
      assertEquals(1, senderNode.path("pendingOutgoing").intValue());
      assertEquals(0, senderNode.path("pendingIncoming").intValue());
      assertEquals(
          Instant.parse(senderNode.path("lastActivity").stringValue()).plus(Duration.ofMinutes(10)),
          Instant.parse(senderNode.path("evictsAt").stringValue()));
      assertEquals(
          1, findById(agents.path("items"), recipient.id()).path("pendingIncoming").intValue());
      assertTrue(agents.path("seq").isNumber());
      assertNotNull(Instant.parse(agents.path("serverTime").stringValue()));

      var questionsResponse =
          get(client, "/api/admin/questions?from=%s".formatted(sender.id()), TOKEN);

      assertEquals(200, questionsResponse.statusCode());
      assertNoSecrets(questionsResponse.body(), sender, recipient);

      var items = json(questionsResponse).path("items");

      assertEquals(2, items.size());
      assertEquals(answered.id().toString(), items.get(0).path("id").stringValue());
      assertEquals("answered", items.get(0).path("status").stringValue());
      assertEquals("json", items.get(0).path("answer").path("excerpt").stringValue());
      assertEquals("api-recipient", items.get(0).path("to").path("name").stringValue());
      assertTrue(items.get(0).path("to").path("role").isMissingNode());
      assertTrue(items.get(1).path("answer").isNull());

      var pending =
          json(get(
                  client,
                  "/api/admin/questions?from=%s&status=PENDING".formatted(sender.id()),
                  TOKEN))
              .path("items");

      assertEquals(1, pending.size());
      assertEquals(asked.id().toString(), pending.get(0).path("id").stringValue());

      var detailResponse = get(client, "/api/admin/questions/" + answered.id(), TOKEN);

      assertEquals(200, detailResponse.statusCode());
      assertNoSecrets(detailResponse.body(), sender, recipient);

      var detail = json(detailResponse);

      assertEquals("shape?", detail.path("text").stringValue());
      assertEquals("json", detail.path("answer").path("text").stringValue());
      assertEquals("role", detail.path("from").path("role").stringValue());
      assertEquals("role", detail.path("to").path("role").stringValue());
    }
  }

  @Test
  void reportsStats() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var stats = json(get(client, "/api/admin/stats", TOKEN));

      assertEquals(broadcaster.getRunId().toString(), stats.path("runId").stringValue());
      assertNotNull(Instant.parse(stats.path("startedAt").stringValue()));
      assertEquals(AgentRegistry.MAX_AGENTS, stats.path("agents").path("max").intValue());
      assertEquals(ConversationService.MAX_ENTRIES, stats.path("questions").path("max").intValue());
      assertEquals(ConversationService.MAX_ENTRIES, stats.path("answers").path("max").intValue());
      assertEquals(
          ConversationService.MAX_QUESTIONS_PER_SENDER,
          stats.path("perSender").path("max").intValue());
      assertEquals(600, stats.path("eviction").path("agentIdleTimeoutSeconds").longValue());
      assertEquals(30, stats.path("eviction").path("intervalSeconds").longValue());
      assertEquals("STATELESS", stats.path("mcp").path("protocol").stringValue());
      assertEquals("/mcp", stats.path("mcp").path("endpoint").stringValue());
      assertEquals(
          ConversationService.EXCERPT_LENGTH,
          stats.path("limits").path("excerptLength").intValue());
    }
  }

  @Test
  void reportsErrorsInTheAdminShape() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      for (var path :
          List.of(
              "/api/admin/questions?from=nope",
              "/api/admin/questions?status=done",
              "/api/admin/questions/nope",
              // UUID.fromString accepts this short form; the admin API does not.
              "/api/admin/questions/1-2-3-4-5")) {
        var response = get(client, path, TOKEN);

        assertEquals(400, response.statusCode(), path);
        assertEquals("bad_request", json(response).path("error").stringValue(), path);
      }

      for (var path : List.of("/api/admin/questions/" + UUID.randomUUID(), "/api/admin/nothing")) {
        var response = get(client, path, TOKEN);

        assertEquals(404, response.statusCode(), path);
        assertEquals("not_found", json(response).path("error").stringValue(), path);
      }

      // A blank filter, as sent for "All", means no filter, like blank from= and to=.
      assertEquals(200, get(client, "/api/admin/questions?status=&from=&to=", TOKEN).statusCode());

      var shortId = delete(client, "/api/admin/agents/1-2-3-4-5", TOKEN);

      assertEquals(400, shortId.statusCode());
      assertEquals("id must be a UUID", json(shortId).path("message").stringValue());

      // Unknown admin paths keep the admin shape whatever the client accepts.
      var plain =
          client.send(
              request("/api/admin/nothing")
                  .header("Authorization", "Bearer " + TOKEN)
                  .header("Accept", "text/plain")
                  .build(),
              HttpResponse.BodyHandlers.ofString());

      assertEquals(404, plain.statusCode());
      assertEquals("not_found", json(plain).path("error").stringValue());

      // Wrong methods on known paths are 405, not 404.
      var post =
          client.send(
              request("/api/admin/agents")
                  .header("Authorization", "Bearer " + TOKEN)
                  .POST(HttpRequest.BodyPublishers.noBody())
                  .build(),
              HttpResponse.BodyHandlers.ofString());

      assertEquals(405, post.statusCode());

      // Paths outside the admin API keep Spring's default 404.
      var outside = get(client, "/not-admin", null);

      assertEquals(404, outside.statusCode());
      assertNotEquals("not_found", json(outside).path("error").stringValue());
    }
  }

  @Test
  void allowsConfiguredBrowserOriginsOnly() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var preflight =
          client.send(
              request("/api/admin/agents")
                  .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                  .header("Origin", "http://localhost:5173")
                  .header("Access-Control-Request-Method", "GET")
                  .header("Access-Control-Request-Headers", "authorization")
                  .build(),
              HttpResponse.BodyHandlers.ofString());

      assertEquals(200, preflight.statusCode());
      assertEquals(
          "http://localhost:5173",
          preflight.headers().firstValue("Access-Control-Allow-Origin").orElseThrow());

      var unauthorized =
          client.send(
              request("/api/admin/agents").header("Origin", "http://localhost:5173").build(),
              HttpResponse.BodyHandlers.ofString());

      // The 401 carries CORS headers so the browser can read it.
      assertEquals(401, unauthorized.statusCode());
      assertTrue(unauthorized.headers().firstValue("Access-Control-Allow-Origin").isPresent());

      var foreign =
          client.send(
              request("/api/admin/agents")
                  .header("Origin", "https://evil.example")
                  .header("Authorization", "Bearer " + TOKEN)
                  .build(),
              HttpResponse.BodyHandlers.ofString());

      assertEquals(403, foreign.statusCode());
    }
  }

  @Test
  void exemptsHealthChecksFromOriginAndCorsChecks() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      for (var origin : List.of("http://localhost:3000", "https://evil.example")) {
        for (var method : List.of("GET", "HEAD")) {
          var response =
              client.send(
                  request("/actuator/health")
                      .method(method, HttpRequest.BodyPublishers.noBody())
                      .header("Origin", origin)
                      .build(),
                  HttpResponse.BodyHandlers.ofString());

          assertEquals(200, response.statusCode(), method + " " + origin);
        }
      }

      // Only read-only health checks are exempt.
      var write =
          client.send(
              request("/actuator/health")
                  .POST(HttpRequest.BodyPublishers.noBody())
                  .header("Origin", "https://evil.example")
                  .build(),
              HttpResponse.BodyHandlers.ofString());

      assertEquals(403, write.statusCode());

      // Other paths keep the origin check.
      var config =
          client.send(
              request("/mcp/config").header("Origin", "https://evil.example").build(),
              HttpResponse.BodyHandlers.ofString());

      assertEquals(403, config.statusCode());

      // HEAD is an allowed CORS method by default.
      var head =
          client.send(
              request("/mcp/config")
                  .method("HEAD", HttpRequest.BodyPublishers.noBody())
                  .header("Origin", "http://localhost:3000")
                  .build(),
              HttpResponse.BodyHandlers.ofString());

      assertEquals(200, head.statusCode());
    }
  }

  @Test
  void deletesAgentsAndQuestions() throws Exception {
    var sender = register("delete-sender");
    var recipient = register("delete-recipient");
    var question =
        conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "remove me");

    try (var client = HttpClient.newHttpClient()) {
      assertEquals(401, delete(client, "/api/admin/questions/" + question.id(), null).statusCode());
      assertEquals(
          204, delete(client, "/api/admin/questions/" + question.id(), TOKEN).statusCode());

      var again = delete(client, "/api/admin/questions/" + question.id(), TOKEN);

      assertEquals(404, again.statusCode());
      assertEquals("not_found", json(again).path("error").stringValue());
      assertEquals(400, delete(client, "/api/admin/agents/nope", TOKEN).statusCode());
      assertEquals(204, delete(client, "/api/admin/agents/" + sender.id(), TOKEN).statusCode());
      assertEquals(404, delete(client, "/api/admin/agents/" + sender.id(), TOKEN).statusCode());
      assertTrue(registry.listAgents().stream().noneMatch(agent -> agent.id().equals(sender.id())));
    }
  }

  @Test
  void rejectsEventStreamsBeyondTheLimit() throws Exception {
    var before = broadcaster.subscriberCount();

    // Placeholder streams accept hello and fail on their next send, so a heartbeat removes them.
    for (var i = before; i < AdminEventBroadcaster.MAX_SUBSCRIBERS; i++) {
      broadcaster.subscribe(new OneShotEmitter());
    }

    try (var client = HttpClient.newHttpClient()) {
      var response =
          client.send(
              request("/api/admin/events")
                  .header("Authorization", "Bearer " + TOKEN)
                  .header("Accept", "text/event-stream")
                  .build(),
              HttpResponse.BodyHandlers.ofString());

      assertEquals(429, response.statusCode());
      assertTrue(
          response
              .headers()
              .firstValue("Content-Type")
              .orElseThrow()
              .startsWith("application/json"));
      assertEquals("too_many_requests", json(response).path("error").stringValue());
    } finally {
      broadcaster.heartbeat();

      var deadline = Instant.now().plusSeconds(5);

      while (broadcaster.subscriberCount() > before && Instant.now().isBefore(deadline)) {
        Thread.onSpinWait();
      }
    }

    assertEquals(before, broadcaster.subscriberCount());
  }

  @Test
  void appliesCorsToMcpTransportsAndSseReconnects() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var mcpPreflight =
          preflight(client, "/mcp", "POST", "content-type,mcp-session-id,mcp-protocol-version");

      assertEquals(200, mcpPreflight.statusCode());
      assertEquals(
          "http://127.0.0.1:5173",
          mcpPreflight.headers().firstValue("Access-Control-Allow-Origin").orElseThrow());
      assertTrue(
          mcpPreflight
              .headers()
              .firstValue("Access-Control-Allow-Headers")
              .orElseThrow()
              .contains("mcp-protocol-version"));

      var reconnect = preflight(client, "/api/admin/events", "GET", "authorization,last-event-id");

      assertTrue(
          reconnect
              .headers()
              .firstValue("Access-Control-Allow-Headers")
              .orElseThrow()
              .contains("last-event-id"));

      var config =
          client.send(
              request("/mcp/config").header("Origin", "http://127.0.0.1:5173").build(),
              HttpResponse.BodyHandlers.ofString());

      assertEquals(200, config.statusCode());
      assertTrue(config.headers().firstValue("Access-Control-Allow-Origin").isPresent());

      var unauthorized =
          client.send(
              request("/api/admin/stats").header("Origin", "http://127.0.0.1:5173").build(),
              HttpResponse.BodyHandlers.ofString());

      // Lets browser code read the 401 challenge and MCP session ids.
      assertTrue(
          unauthorized
              .headers()
              .firstValue("Access-Control-Expose-Headers")
              .orElseThrow()
              .contains("WWW-Authenticate"));
    }
  }

  @Test
  void streamsSequencedEventsConsistentWithSnapshots() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var response =
          client.send(
              request("/api/admin/events").header("Authorization", "Bearer " + TOKEN).build(),
              HttpResponse.BodyHandlers.ofLines());

      assertEquals(200, response.statusCode());
      assertTrue(
          response
              .headers()
              .firstValue("Content-Type")
              .orElseThrow()
              .startsWith("text/event-stream"));

      try (var lines = response.body()) {
        var stream = lines.iterator();

        var hello = nextEvent(stream);

        assertEquals("hello", hello.get("event"));

        var helloData = mapper.readTree(hello.get("data"));
        var helloSeq = helloData.path("seq").longValue();

        assertEquals(broadcaster.getRunId().toString(), helloData.path("runId").stringValue());

        var sender = register("stream-sender");
        var recipient = register("stream-recipient");
        var question =
            conversations.askQuestion(sender.token(), recipient.id(), UUID.randomUUID(), "live?");

        var first = nextEvent(stream);

        assertEquals("agent-registered", first.get("event"));
        assertEquals(Long.toString(helloSeq + 1), first.get("id"));
        assertEquals(
            "stream-sender",
            mapper.readTree(first.get("data")).path("agent").path("name").stringValue());

        assertEquals("agent-registered", nextEvent(stream).get("event"));

        var asked = nextEvent(stream);
        var askedData = mapper.readTree(asked.get("data"));

        assertEquals("question-asked", asked.get("event"));
        assertEquals("question-asked", askedData.path("type").stringValue());
        assertEquals(helloSeq + 3, askedData.path("seq").longValue());
        assertEquals(question.id().toString(), askedData.path("questionId").stringValue());
        assertEquals("live?", askedData.path("excerpt").stringValue());
        assertFalse(asked.get("data").contains(sender.token().toString()));

        var snapshot = json(get(client, "/api/admin/questions", TOKEN));

        assertEquals(helloSeq + 3, snapshot.path("seq").longValue());

        broadcaster.heartbeat();

        var heartbeat = nextEvent(stream);

        assertEquals("heartbeat", heartbeat.get("event"));
        assertNull(heartbeat.get("id"));
        assertTrue(mapper.readTree(heartbeat.get("data")).path("seq").isMissingNode());
      }
    }
  }

  private Registration register(String name) {
    return registry.register(UUID.randomUUID(), name, "role");
  }

  private HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create("http://localhost:%d%s".formatted(port, path)))
        .timeout(Duration.ofSeconds(10));
  }

  private HttpResponse<String> get(HttpClient client, String path, String token)
      throws IOException, InterruptedException {
    var builder = request(path);

    if (token != null) {
      builder.header("Authorization", "Bearer " + token);
    }

    return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> delete(HttpClient client, String path, String token)
      throws IOException, InterruptedException {
    var builder = request(path).DELETE();

    if (token != null) {
      builder.header("Authorization", "Bearer " + token);
    }

    return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> preflight(
      HttpClient client, String path, String method, String headers)
      throws IOException, InterruptedException {
    return client.send(
        request(path)
            .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
            .header("Origin", "http://127.0.0.1:5173")
            .header("Access-Control-Request-Method", method)
            .header("Access-Control-Request-Headers", headers)
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private JsonNode json(HttpResponse<String> response) {
    return mapper.readTree(response.body());
  }

  private static JsonNode findById(JsonNode items, UUID id) {
    for (var item : items) {
      if (id.toString().equals(item.path("id").stringValue())) {
        return item;
      }
    }

    throw new AssertionError("No item with id=%s in %s".formatted(id, items));
  }

  private static void assertNoSecrets(String body, Registration... agents) {
    assertFalse(body.contains("token"), body);
    assertFalse(body.contains("requestId"), body);

    for (var agent : agents) {
      assertFalse(body.contains(agent.token().toString()), body);
    }
  }

  /** Reads one SSE event (fields until a blank line), failing after five seconds. */
  private static Map<String, String> nextEvent(Iterator<String> lines) throws Exception {
    return CompletableFuture.supplyAsync(
            () -> {
              var fields = new HashMap<String, String>();

              while (lines.hasNext()) {
                var line = lines.next();

                if (line.isEmpty()) {
                  if (!fields.isEmpty()) {
                    return fields;
                  }

                  continue;
                }

                var colon = line.indexOf(':');

                if (colon > 0) {
                  fields.merge(
                      line.substring(0, colon),
                      line.substring(colon + 1).stripLeading(),
                      (a, b) -> a + "\n" + b);
                }
              }

              throw new IllegalStateException("Event stream ended");
            })
        .get(5, TimeUnit.SECONDS);
  }

  /** Accepts its first event (hello) and fails every later send, like a disconnected client. */
  private static final class OneShotEmitter extends SseEmitter {

    private final AtomicInteger sends = new AtomicInteger();

    @Override
    public void send(SseEventBuilder builder) throws IOException {
      if (sends.incrementAndGet() > 1) {
        throw new IOException("client gone");
      }
    }

    @Override
    public void complete() {
      // Never attached to a response.
    }
  }
}
