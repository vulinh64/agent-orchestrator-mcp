package com.vulinh.service;

import static org.junit.jupiter.api.Assertions.*;

import module java.base;

import com.vulinh.config.McpProperties;
import com.vulinh.config.McpProperties.Format;
import com.vulinh.data.AnswerHeader;
import com.vulinh.data.ConversationSnapshot;
import dev.toonformat.jtoon.JToon;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ToolResultEncoderTest {

  private final JsonMapper mapper = JsonMapper.builder().build();

  private final ConversationSnapshot snapshot =
      ConversationSnapshot.builder()
          .sequence(1795844430098699L)
          .answered(
              List.of(
                  AnswerHeader.builder()
                      .questionId(UUID.fromString("2eaa7d6a-428b-475e-aaf2-1c659f6d0001"))
                      .from(UUID.fromString("2eaa7d6a-428b-475e-aaf2-1c659f6d0002"))
                      .textLength(19)
                      .excerpt("Line one\nline, two")
                      .truncated(false)
                      .createdAt(Instant.parse("2026-01-01T00:00:00Z"))
                      .retainedUntil(Instant.parse("2026-01-01T00:10:00Z"))
                      .build()))
          .build();

  @Test
  void toonIsTheDefaultAndCarriesTheSameFieldsAsJson() {
    assertEquals(Format.TOON, McpProperties.builder().build().toolResult().format());

    var json = encoder(Format.JSON).encode(snapshot);
    var toon = encoder(Format.TOON).encode(snapshot);

    assertTrue(json.startsWith("{\"sequence\":1795844430098699"), json);
    assertTrue(toon.startsWith("sequence: 1795844430098699"), toon);
    assertTrue(toon.contains("answered[1]{"), toon);
    assertTrue(toon.length() < json.length(), toon);
    assertEquals(mapper.readTree(json), mapper.readTree(JToon.decodeToJson(toon)));
  }

  private ToolResultEncoder encoder(Format format) {
    return new ToolResultEncoder(
        McpProperties.builder()
            .toolResult(McpProperties.ToolResult.builder().format(format).build())
            .build(),
        mapper);
  }
}
