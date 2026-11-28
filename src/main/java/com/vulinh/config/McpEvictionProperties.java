package com.vulinh.config;

import module java.base;

import lombok.Builder;
import lombok.With;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Builder
@With
@ConfigurationProperties("mcp.eviction")
public record McpEvictionProperties(
    Boolean enabled,
    Duration interval,
    Duration questionTimeout,
    Duration answerRetention,
    Duration agentIdleTimeout) {

  public McpEvictionProperties {
    enabled = enabled == null || enabled;
    interval = positive(interval, Duration.ofSeconds(30), "interval");
    questionTimeout = positive(questionTimeout, Duration.ofMinutes(10), "questionTimeout");
    answerRetention = positive(answerRetention, Duration.ofMinutes(10), "answerRetention");
    agentIdleTimeout = positive(agentIdleTimeout, Duration.ofMinutes(10), "agentIdleTimeout");
  }

  private static Duration positive(Duration value, Duration fallback, String name) {
    var result = value == null ? fallback : value;

    if (result.isNegative() || result.isZero()) {
      throw new IllegalArgumentException("mcp.eviction.%s must be positive".formatted(name));
    }

    return result;
  }
}
