package com.vulinh.service;

import com.vulinh.config.McpProperties;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Component;

/**
 * Periodically reclaims expired coordination state, every {@code mcp.eviction.interval} as bound
 * and validated by {@link McpProperties} (not a raw placeholder, so a blank value falls back to the
 * default and {@code /api/admin/stats} reports the interval actually used).
 *
 * <p>Whether it runs is decided by the bound {@code McpProperties.Eviction.enabled()} too, never by
 * the raw property string, so the job, {@code /api/admin/stats} and {@code evictsAt} always agree
 * (Spring's other true values such as {@code on} and a blank value both mean enabled).
 */
@Component
@RequiredArgsConstructor
public class CoordinationEviction implements SchedulingConfigurer {

  private final ConversationService conversationService;
  private final McpProperties properties;

  public void evictExpiredEntries() {
    conversationService.evictExpiredEntries();
  }

  @Override
  public void configureTasks(@NonNull ScheduledTaskRegistrar registrar) {
    var eviction = properties.eviction();

    if (Boolean.TRUE.equals(eviction.enabled())) {
      registrar.addFixedDelayTask(this::evictExpiredEntries, eviction.interval());
    }
  }
}
