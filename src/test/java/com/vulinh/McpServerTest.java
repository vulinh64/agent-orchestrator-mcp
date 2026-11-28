package com.vulinh;

import static org.junit.jupiter.api.Assertions.*;

import module java.base;
import module java.net.http;

import com.vulinh.service.ConversationService;
import dev.toonformat.jtoon.JToon;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// Eviction settings are pinned so environment variables cannot change the rendered instructions.
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "mcp.eviction.question-timeout=45s",
      "mcp.eviction.answer-retention=90s",
      "mcp.eviction.agent-idle-timeout=10m"
    })
class McpServerTest {

  private static final Set<String> TOOLS =
      Set.of(
          "get_instructions",
          "register",
          "list_agents",
          "ask_question",
          "answer_question",
          "poll_updates",
          "get_question",
          "get_answer",
          "cancel_question",
          "unregister");

  private static final String TOOLS_LIST =
      """
      {"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}
      """;

  @LocalServerPort private int port;
  @Autowired private JsonMapper mapper;

  @Test
  void advertisesToolsWithAnnotationsAndParameterDescriptions() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var tools = mapper.readTree(post(client, TOOLS_LIST).body()).path("result").path("tools");

      assertEquals(TOOLS.size(), tools.size());

      for (var tool : tools) {
        var name = tool.path("name").stringValue();
        var annotations = tool.path("annotations");

        assertTrue(TOOLS.contains(name), name);
        assertEquals(
            Set.of("get_instructions", "list_agents", "poll_updates", "get_question", "get_answer")
                .contains(name),
            annotations.path("readOnlyHint").booleanValue(),
            name);
        assertEquals(
            Set.of("cancel_question", "unregister").contains(name),
            annotations.path("destructiveHint").booleanValue(),
            name);
        assertTrue(annotations.path("idempotentHint").booleanValue(), name);
        assertFalse(annotations.path("openWorldHint").booleanValue(), name);

        var properties = tool.path("inputSchema").path("properties");

        assertEquals(
            Set.of("list_agents", "get_instructions").contains(name),
            properties.isEmpty(),
            tool.toString());

        for (var property : properties) {
          assertFalse(property.path("description").stringValue("").isBlank(), tool.toString());
        }
      }
    }
  }

  @Test
  void providesInstructionsAtInitializationAndThroughATokenFreeTool() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var initialize =
          """
          {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"test","version":"1"}}}
          """;
      var instructions =
          mapper
              .readTree(post(client, initialize).body())
              .path("result")
              .path("instructions")
              .stringValue("");

      assertTrue(instructions.contains("poll_updates"), instructions);
      assertTrue(instructions.contains("expire 45 seconds after creation"), instructions);
      assertTrue(instructions.contains("kept for 1 minute 30 seconds"), instructions);
      assertTrue(instructions.contains("inactive for 10 minutes"), instructions);
      assertTrue(
          instructions.contains("first " + ConversationService.EXCERPT_LENGTH + " characters"),
          instructions);
      assertTrue(
          instructions.contains("up to " + ConversationService.MAX_TEXT_LENGTH + " characters"),
          instructions);
      assertFalse(Pattern.compile("\\{[A-Za-z]+}").matcher(instructions).find(), instructions);
      assertTrue(instructions.contains("Tool results are encoded as TOON"), instructions);

      var descriptions = new HashMap<String, String>();

      for (var tool :
          mapper.readTree(post(client, TOOLS_LIST).body()).path("result").path("tools")) {
        descriptions.put(tool.path("name").stringValue(), tool.path("description").stringValue());
      }

      assertTrue(
          descriptions
              .get("poll_updates")
              .contains("first " + ConversationService.EXCERPT_LENGTH + " characters"));
      assertTrue(
          descriptions
              .get("ask_question")
              .contains(ConversationService.MAX_TEXT_LENGTH + " characters"));

      var response = toolCall(client, "get_instructions", Map.of());

      assertFalse(response.path("result").path("isError").booleanValue(), response.toString());
      assertEquals(
          instructions, response.path("result").path("content").get(0).path("text").stringValue());
    }
  }

  @Test
  void exchangesMessagesWithTokensAndReportsToolErrorsOverHttp() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var registration =
          call(
              client,
              "register",
              Map.of(
                  "requestId",
                  "5b609ac7-12a0-4e95-9f0e-f0f1b2d61671",
                  "preferredName",
                  "backend",
                  "role",
                  "API"));
      var agentId = registration.path("id").stringValue();
      var token = registration.path("token").stringValue();

      assertEquals("backend", registration.path("name").stringValue());
      assertNotEquals(agentId, token);

      var listed = call(client, "list_agents", Map.of());

      assertFalse(listed.toString().contains(token), listed.toString());

      var question =
          call(
              client,
              "ask_question",
              Map.of(
                  "token",
                  token,
                  "to",
                  agentId,
                  "requestId",
                  "7c20b51b-06b1-4c3e-a3f8-3bd2b758365e",
                  "text",
                  "API contract?"));
      var questionId = question.path("id").stringValue();

      assertFalse(question.has("text"), question.toString());
      assertEquals("API contract?".length(), question.path("textLength").intValue());

      var snapshot = call(client, "poll_updates", Map.of("token", token));
      var rawSnapshot = rawText(client, "poll_updates", Map.of("token", token));

      assertFalse(rawSnapshot.startsWith("{"), rawSnapshot);
      assertTrue(rawSnapshot.contains("incoming[1]{"), rawSnapshot);
      var inbox = snapshot.path("incoming");

      assertEquals("backend", inbox.get(0).path("fromName").stringValue());
      assertEquals(questionId, inbox.get(0).path("id").stringValue());
      assertEquals("API contract?", inbox.get(0).path("excerpt").stringValue());
      assertFalse(inbox.get(0).path("truncated").booleanValue(), inbox.toString());
      assertFalse(inbox.get(0).has("text"), inbox.toString());

      var answerArgs = Map.of("token", token, "questionId", questionId);

      assertEquals(
          "API contract?", call(client, "get_question", answerArgs).path("text").stringValue());
      assertEquals(0, call(client, "get_answer", answerArgs).size());

      var cursor = snapshot.path("sequence").longValue();
      var deltaArgs = Map.<String, Object>of("token", token, "afterSequence", cursor);

      assertTrue(call(client, "poll_updates", deltaArgs).path("incoming").isEmpty());

      var tooNew = toolCall(client, "poll_updates", Map.of("token", token, "afterSequence", 999));

      assertTrue(tooNew.path("result").path("isError").booleanValue(), tooNew.toString());

      var answered =
          call(
              client,
              "answer_question",
              Map.of("token", token, "questionId", questionId, "text", "An array of users"));

      assertFalse(answered.has("text"), answered.toString());
      assertEquals(
          questionId,
          call(client, "poll_updates", deltaArgs)
              .path("answered")
              .get(0)
              .path("questionId")
              .stringValue());
      assertEquals(
          "An array of users",
          call(client, "get_answer", answerArgs).get(0).path("text").stringValue());

      var impersonation = toolCall(client, "poll_updates", Map.of("token", agentId));

      assertTrue(
          impersonation.path("result").path("isError").booleanValue(), impersonation.toString());

      assertEquals(
          questionId, call(client, "cancel_question", answerArgs).path("id").stringValue());
      assertEquals(
          agentId, call(client, "unregister", Map.of("token", token)).path("id").stringValue());
      assertEquals(0, call(client, "list_agents", Map.of()).size());
    }
  }

  @Test
  void rejectsMalformedRegistrationRequestIdOverHttp() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var response =
          toolCall(
              client,
              "register",
              Map.of("requestId", "not-a-uuid", "preferredName", "invalid", "role", "test"));

      assertTrue(
          response.has("error") || response.path("result").path("isError").booleanValue(),
          response.toString());
    }
  }

  @Test
  void rejectsBrowserRequestsFromUntrustedOrigins() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      assertEquals(403, post(client, TOOLS_LIST, "https://evil.example").statusCode());
      assertEquals(403, post(client, TOOLS_LIST, "null").statusCode());
      assertEquals(200, post(client, TOOLS_LIST, "http://localhost:3000").statusCode());
      assertEquals(200, post(client, TOOLS_LIST, "http://127.0.0.1").statusCode());
      assertEquals(200, post(client, TOOLS_LIST, "http://[::1]:8080").statusCode());
    }
  }

  // Calls a tool, asserts success and returns its structured JSON result.
  private JsonNode call(HttpClient client, String name, Map<String, ?> arguments) throws Exception {
    var response = toolCall(client, name, arguments);

    assertFalse(response.has("error"), response.toString());

    var result = response.path("result");

    assertFalse(result.path("isError").booleanValue(), response.toString());

    // Tool results are TOON by default; decode to JSON for structural assertions.
    return mapper.readTree(
        JToon.decodeToJson(result.path("content").get(0).path("text").stringValue()));
  }

  private String rawText(HttpClient client, String name, Map<String, ?> arguments)
      throws Exception {
    return toolCall(client, name, arguments)
        .path("result")
        .path("content")
        .get(0)
        .path("text")
        .stringValue();
  }

  private JsonNode toolCall(HttpClient client, String name, Map<String, ?> arguments)
      throws Exception {
    var body =
        mapper.writeValueAsString(
            Map.of(
                "jsonrpc",
                "2.0",
                "id",
                UUID.randomUUID().toString(),
                "method",
                "tools/call",
                "params",
                Map.of("name", name, "arguments", arguments)));
    var response = post(client, body);

    assertEquals(200, response.statusCode(), response.body());

    return mapper.readTree(response.body());
  }

  private HttpResponse<String> post(HttpClient client, String body) throws Exception {
    return post(client, body, null);
  }

  private HttpResponse<String> post(HttpClient client, String body, String origin)
      throws Exception {
    // MCP defines this header; it is not in the IDE's general HTTP header registry.
    //noinspection UastIncorrectHttpHeaderInspection
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", "2025-03-26");

    if (origin != null) {
      request.header("Origin", origin);
    }

    return client.send(
        request.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
