package com.vulinh.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import module java.base;

import com.vulinh.config.McpProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

class CoordinationEvictionConfigurationTest {

  private final ApplicationContextRunner contextRunner =
      new ApplicationContextRunner()
          .withUserConfiguration(SchedulingConfiguration.class)
          .withBean(ConversationService.class, () -> mock(ConversationService.class));

  @Test
  void enablesCleanupByDefaultWithThirtySecondDelay() {
    assertDelay(Duration.ofSeconds(30));
  }

  @Test
  void configuredTimeoutsDoNotChangeSchedulingDelay() {
    assertDelay(
        Duration.ofSeconds(30),
        "mcp.eviction.question-timeout=45s",
        "mcp.eviction.answer-retention=1m",
        "mcp.eviction.agent-idle-timeout=2m",
        "mcp.eviction.enabled=true");
  }

  @Test
  void configuredIntervalControlsSchedulingDelay() {
    assertDelay(Duration.ofSeconds(5), "mcp.eviction.interval=5s");
  }

  @Test
  void blankIntervalUsesTheBoundDefault() {
    // MCP_EVICTION_INTERVAL set but empty: the schedule matches what /api/admin/stats reports.
    assertDelay(Duration.ofSeconds(30), "mcp.eviction.interval=");
  }

  @Test
  void cleanupDelegatesToCombinedEviction() {
    var service = mock(ConversationService.class);
    var eviction = new CoordinationEviction(service, McpProperties.builder().build());
    eviction.evictExpiredEntries();
    verify(service).evictExpiredEntries();
    verifyNoMoreInteractions(service);
  }

  @Test
  void killSwitchPreventsScheduling() {
    contextRunner
        .withPropertyValues("mcp.eviction.enabled=false")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean(ScheduledTaskHolder.class).getScheduledTasks()).isEmpty();
            });
  }

  @Test
  void otherTrueValuesAndBlankEnableCleanupLikeTheBoundProperties() {
    // The job follows McpProperties, so /api/admin/stats and evictsAt always agree with it.
    assertDelay(Duration.ofSeconds(30), "mcp.eviction.enabled=on");
    assertDelay(Duration.ofSeconds(30), "mcp.eviction.enabled=");
  }

  private void assertDelay(Duration delay, String... properties) {
    contextRunner
        .withPropertyValues(properties)
        .run(
            context -> {
              assertThat(context).hasNotFailed().hasSingleBean(CoordinationEviction.class);
              var tasks = context.getBean(ScheduledTaskHolder.class).getScheduledTasks();
              assertThat(tasks).hasSize(1);
              assertThat(((FixedDelayTask) tasks.iterator().next().getTask()).getIntervalDuration())
                  .isEqualTo(delay);
            });
  }

  @Configuration(proxyBeanMethods = false)
  @EnableScheduling
  @EnableConfigurationProperties(McpProperties.class)
  @Import(CoordinationEviction.class)
  static class SchedulingConfiguration {}
}
