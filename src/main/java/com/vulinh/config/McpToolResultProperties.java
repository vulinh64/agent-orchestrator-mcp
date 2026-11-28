package com.vulinh.config;

import lombok.Builder;
import lombok.With;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Encoding of structured MCP tool results; independent of the startup banner format. */
@Builder
@With
@ConfigurationProperties("mcp.tool-result")
public record McpToolResultProperties(Format format) {

  public McpToolResultProperties {
    format = format == null ? Format.TOON : format;
  }

  public enum Format {
    JSON,
    TOON
  }
}
