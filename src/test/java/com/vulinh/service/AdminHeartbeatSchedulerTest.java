package com.vulinh.service;

import static org.junit.jupiter.api.Assertions.*;

import module java.base;

import com.vulinh.MutableClock;
import com.vulinh.config.McpProperties;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.config.IntervalTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

class AdminHeartbeatSchedulerTest {

  private final AdminEventBroadcaster events =
      new AdminEventBroadcaster(MutableClock.startingAt("2026-01-01T00:00:00Z"));

  @Test
  void schedulesFromValidatedProperties() {
    var interval = Duration.ofSeconds(5);
    var task =
        onlyTask(
            McpProperties.builder()
                .admin(McpProperties.Admin.builder().heartbeatInterval(interval).build())
                .build());

    assertEquals(interval, task.getIntervalDuration());
    assertEquals(interval, task.getInitialDelayDuration());
  }

  @Test
  void missingIntervalFallsBackToDefault() {
    assertEquals(
        Duration.ofSeconds(15), onlyTask(McpProperties.builder().build()).getIntervalDuration());
  }

  private IntervalTask onlyTask(McpProperties properties) {
    var registrar = new ScheduledTaskRegistrar();

    new AdminHeartbeatScheduler(events, properties).configureTasks(registrar);

    assertEquals(1, registrar.getFixedDelayTaskList().size());

    return registrar.getFixedDelayTaskList().getFirst();
  }
}
