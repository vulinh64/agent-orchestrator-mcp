package com.vulinh.config;

import module java.base;

import lombok.Builder;
import lombok.With;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.NonNull;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * All application settings under {@code mcp.*}, bound once. Each section defaults when absent, so
 * {@code McpProperties.builder().build()} yields the production defaults.
 *
 * @param admin {@code mcp.admin}: admin REST API token and event-stream heartbeat
 * @param banner {@code mcp.banner}: startup banner and {@code /mcp/config} format
 * @param eviction {@code mcp.eviction}: scheduled cleanup and lifetimes
 * @param security {@code mcp.security}: allowed browser origins
 * @param toolResult {@code mcp.tool-result}: encoding of structured MCP tool results
 */
@Builder
@With
@ConfigurationProperties("mcp")
public record McpProperties(
    Admin admin, Banner banner, Eviction eviction, Security security, ToolResult toolResult) {

  public McpProperties {
    admin = admin == null ? Admin.builder().build() : admin;
    banner = banner == null ? Banner.builder().build() : banner;
    eviction = eviction == null ? Eviction.builder().build() : eviction;
    security = security == null ? Security.builder().build() : security;
    toolResult = toolResult == null ? ToolResult.builder().build() : toolResult;
  }

  /** Text formats for the connection banner and tool results. */
  public enum Format {
    JSON,
    TOON
  }

  /**
   * Admin API settings. The admin API is disabled (every {@code /api/admin/**} path returns 404)
   * unless a non-blank {@code token} is configured.
   */
  @Builder
  @With
  public record Admin(String token, Duration heartbeatInterval) {

    public Admin {
      token = StringUtils.trimToNull(token);
      heartbeatInterval =
          positive(heartbeatInterval, Duration.ofSeconds(15), "admin.heartbeat-interval");
    }

    public boolean enabled() {
      return token != null;
    }

    /** Compares in constant time; always false when the admin API is disabled. */
    public boolean accepts(String candidate) {
      return enabled()
          && candidate != null
          && MessageDigest.isEqual(
              token.getBytes(StandardCharsets.UTF_8), candidate.getBytes(StandardCharsets.UTF_8));
    }

    // Keeps the token out of logs and error messages.
    @Override
    public @NonNull String toString() {
      return "Admin[token=%s, heartbeatInterval=%s]"
          .formatted(enabled() ? "***" : "<unset>", heartbeatInterval);
    }

    /** Lombok fills in the rest; its generated toString would print the token in plain text. */
    public static class AdminBuilder {

      @Override
      public @NonNull String toString() {
        return "Admin.AdminBuilder(token=%s, heartbeatInterval=%s)"
            .formatted(StringUtils.isBlank(token) ? "<unset>" : "***", heartbeatInterval);
      }
    }
  }

  /** Format of the startup connection banner and {@code /mcp/config}; JSON by default. */
  @Builder
  @With
  public record Banner(Format format) {

    public Banner {
      format = format == null ? Format.JSON : format;
    }
  }

  /** Scheduled cleanup settings; every duration must be positive. */
  @Builder
  @With
  public record Eviction(
      Boolean enabled,
      Duration interval,
      Duration questionTimeout,
      Duration answerRetention,
      Duration agentIdleTimeout) {

    public Eviction {
      enabled = enabled == null || enabled;
      interval = positive(interval, Duration.ofSeconds(30), "eviction.interval");
      questionTimeout =
          positive(questionTimeout, Duration.ofMinutes(10), "eviction.question-timeout");
      answerRetention =
          positive(answerRetention, Duration.ofMinutes(10), "eviction.answer-retention");
      agentIdleTimeout =
          positive(agentIdleTimeout, Duration.ofMinutes(10), "eviction.agent-idle-timeout");
    }
  }

  /**
   * Browser access. Requests without an {@code Origin} header (normal MCP clients) are always
   * allowed; browser requests from origins outside {@code allowedOriginPatterns} are rejected to
   * prevent DNS-rebinding and cross-site calls. Allowed origins also receive CORS headers on every
   * path, shaped by {@code cors}.
   */
  @Builder
  @With
  public record Security(List<String> allowedOriginPatterns, Cors cors) {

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

    public Security {
      allowedOriginPatterns =
          allowedOriginPatterns == null
              ? DEFAULT_ALLOWED_ORIGIN_PATTERNS
              : List.copyOf(allowedOriginPatterns);
      cors = cors == null ? Cors.builder().build() : cors;
    }
  }

  /**
   * CORS response settings for the allowed origins ({@code mcp.security.cors}). Defaults cover the
   * MCP Streamable HTTP and SSE transports and the admin API: bearer tokens, MCP session and
   * protocol headers, and SSE reconnection. Credentials (cookies) are never allowed.
   */
  @Builder
  @With
  public record Cors(
      List<String> allowedMethods,
      List<String> allowedHeaders,
      List<String> exposedHeaders,
      Duration maxAge) {

    public static final List<String> DEFAULT_ALLOWED_METHODS =
        List.of("GET", "HEAD", "POST", "DELETE", "OPTIONS");

    public static final List<String> DEFAULT_ALLOWED_HEADERS =
        List.of(
            "Authorization",
            "Content-Type",
            "Accept",
            "Cache-Control",
            "Last-Event-ID",
            "Mcp-Session-Id",
            "Mcp-Protocol-Version");

    public static final List<String> DEFAULT_EXPOSED_HEADERS =
        List.of("Mcp-Session-Id", "WWW-Authenticate");

    public Cors {
      allowedMethods =
          allowedMethods == null ? DEFAULT_ALLOWED_METHODS : List.copyOf(allowedMethods);
      allowedHeaders =
          allowedHeaders == null ? DEFAULT_ALLOWED_HEADERS : List.copyOf(allowedHeaders);
      exposedHeaders =
          exposedHeaders == null ? DEFAULT_EXPOSED_HEADERS : List.copyOf(exposedHeaders);
      maxAge = positive(maxAge, Duration.ofMinutes(30), "security.cors.max-age");
    }
  }

  /** Encoding of structured MCP tool results; independent of the banner format. */
  @Builder
  @With
  public record ToolResult(Format format) {

    public ToolResult {
      format = format == null ? Format.TOON : format;
    }
  }

  private static Duration positive(Duration value, Duration fallback, String name) {
    var result = value == null ? fallback : value;

    if (result.isNegative() || result.isZero()) {
      throw new IllegalArgumentException("mcp.%s must be positive".formatted(name));
    }

    return result;
  }
}
