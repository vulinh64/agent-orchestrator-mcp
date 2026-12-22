package com.vulinh.service;

import com.vulinh.config.McpProperties;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Component;

/**
 * Schedules {@link AdminEventBroadcaster#heartbeat()} every {@code mcp.admin.heartbeat-interval},
 * read from the validated {@link McpProperties} rather than a raw placeholder, so a blank value
 * falls back to the default and relaxed property names apply. The task is registered with Spring's
 * scheduling infrastructure, which also cancels it on shutdown.
 */
@Component
@RequiredArgsConstructor
public class AdminHeartbeatScheduler implements SchedulingConfigurer {

  private final AdminEventBroadcaster events;
  private final McpProperties properties;

  @Override
  public void configureTasks(@NonNull ScheduledTaskRegistrar registrar) {
    var interval = properties.admin().heartbeatInterval();

    registrar.addFixedDelayTask(new FixedDelayTask(events::heartbeat, interval, interval));
  }
}
