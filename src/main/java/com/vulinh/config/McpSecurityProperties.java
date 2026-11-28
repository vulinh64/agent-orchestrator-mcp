package com.vulinh.config;

import module java.base;

import lombok.Builder;
import lombok.With;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Browser origins allowed to call the server. Requests without an {@code Origin} header (normal MCP
 * clients) are always allowed; browser requests from other origins are rejected to prevent
 * DNS-rebinding and cross-site calls.
 */
@Builder
@With
@ConfigurationProperties("mcp.security")
public record McpSecurityProperties(List<String> allowedOriginPatterns) {

  // Plain-HTTP loopback origins are intentional: local browser tools rarely use TLS.
  @SuppressWarnings("HttpUrlsUsage")
  public static final List<String> DEFAULT_ALLOWED_ORIGIN_PATTERNS =
      List.of(
          "http://localhost:[*]",
          "https://localhost:[*]",
          "http://127.0.0.1:[*]",
          "https://127.0.0.1:[*]",
          "http://[::1]:[*]",
          "https://[::1]:[*]");

  public McpSecurityProperties {
    allowedOriginPatterns =
        allowedOriginPatterns == null
            ? DEFAULT_ALLOWED_ORIGIN_PATTERNS
            : List.copyOf(allowedOriginPatterns);
  }
}
