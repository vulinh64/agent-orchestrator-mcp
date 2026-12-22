package com.vulinh;

import static org.junit.jupiter.api.Assertions.*;

import module java.base;
import module java.net.http;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

// An explicitly blank token overrides MCP_ADMIN_TOKEN from the environment. A blank heartbeat
// interval (MCP_ADMIN_HEARTBEAT_INTERVAL set but empty) falls back to the default.
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"mcp.admin.token=", "mcp.admin.heartbeat-interval="})
class AdminApiDisabledTest {

  @LocalServerPort private int port;
  @Autowired private JsonMapper mapper;

  @Test
  void everyAdminPathIsNotFoundWithoutConfiguredToken() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      for (var path : List.of("/api/admin/agents", "/api/admin/stats", "/api/admin/events")) {
        var response =
            client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:%d%s".formatted(port, path)))
                    .header("Authorization", "Bearer anything")
                    .build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(404, response.statusCode(), path);
        assertEquals("not_found", mapper.readTree(response.body()).path("error").stringValue());
      }
    }
  }
}
