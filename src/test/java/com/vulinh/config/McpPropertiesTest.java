package com.vulinh.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

import module java.base;

import com.vulinh.config.McpProperties.Format;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class McpPropertiesTest {

  private final ApplicationContextRunner contextRunner =
      new ApplicationContextRunner().withUserConfiguration(PropertiesConfiguration.class);

  @Test
  void missingSectionsUseDefaults() {
    var properties = McpProperties.builder().build();

    assertFalse(properties.admin().enabled());
    assertEquals(Duration.ofSeconds(15), properties.admin().heartbeatInterval());
    assertEquals(Format.JSON, properties.banner().format());
    assertTrue(properties.eviction().enabled());
    assertEquals(Duration.ofSeconds(30), properties.eviction().interval());
    assertEquals(Duration.ofMinutes(10), properties.eviction().agentIdleTimeout());
    assertEquals(
        McpProperties.Security.DEFAULT_ALLOWED_ORIGIN_PATTERNS,
        properties.security().allowedOriginPatterns());
    assertEquals(
        McpProperties.Cors.DEFAULT_ALLOWED_HEADERS, properties.security().cors().allowedHeaders());
    assertEquals(Duration.ofMinutes(30), properties.security().cors().maxAge());
    assertEquals(Format.TOON, properties.toolResult().format());
  }

  @Test
  void bindsEverySectionFromOnePrefix() {
    contextRunner
        .withPropertyValues(
            "mcp.admin.token= secret ",
            "mcp.admin.heartbeat-interval=5s",
            "mcp.banner.format=TOON",
            "mcp.eviction.question-timeout=45s",
            "mcp.security.allowed-origin-patterns=https://dash.example,http://localhost:[*]",
            "mcp.security.cors.allowed-headers=Authorization,X-Trace-Id",
            "mcp.security.cors.max-age=1m",
            "mcp.tool-result.format=JSON")
        .run(
            context -> {
              var properties = context.getBean(McpProperties.class);

              assertTrue(properties.admin().accepts("secret"));
              assertFalse(properties.admin().accepts("Secret"));
              assertEquals(Duration.ofSeconds(5), properties.admin().heartbeatInterval());
              assertEquals(Format.TOON, properties.banner().format());
              assertEquals(Duration.ofSeconds(45), properties.eviction().questionTimeout());
              assertEquals(Duration.ofMinutes(10), properties.eviction().answerRetention());
              assertEquals(
                  List.of("https://dash.example", "http://localhost:[*]"),
                  properties.security().allowedOriginPatterns());
              assertEquals(
                  List.of("Authorization", "X-Trace-Id"),
                  properties.security().cors().allowedHeaders());
              assertEquals(
                  McpProperties.Cors.DEFAULT_EXPOSED_HEADERS,
                  properties.security().cors().exposedHeaders());
              assertEquals(Duration.ofMinutes(1), properties.security().cors().maxAge());
              assertEquals(Format.JSON, properties.toolResult().format());
              assertThat(properties.toString()).doesNotContain("secret");
              assertThat(McpProperties.Admin.builder().token("secret").toString())
                  .doesNotContain("secret");
            });
  }

  @Test
  void rejectsNonPositiveDurations() {
    contextRunner
        .withPropertyValues("mcp.eviction.interval=0s")
        .run(context -> assertThat(context).hasFailed());

    var exception =
        assertThrows(
            IllegalArgumentException.class,
            () -> McpProperties.Admin.builder().heartbeatInterval(Duration.ofSeconds(-1)).build());

    assertEquals("mcp.admin.heartbeat-interval must be positive", exception.getMessage());
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(McpProperties.class)
  static class PropertiesConfiguration {}
}
