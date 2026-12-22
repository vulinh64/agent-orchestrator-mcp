package com.vulinh.service;

import com.vulinh.config.McpProperties;
import dev.toonformat.jtoon.JToon;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Encodes structured tool results as TOON (default) or compact JSON. Values are serialized through
 * Spring's {@link JsonMapper} first, so both formats carry the same fields.
 */
@Component
@RequiredArgsConstructor
public class ToolResultEncoder {

  private final McpProperties properties;
  private final JsonMapper mapper;

  public String encode(Object value) {
    var json = mapper.writeValueAsString(value);

    return switch (properties.toolResult().format()) {
      case JSON -> json;
      case TOON -> JToon.encodeJson(json);
    };
  }
}
