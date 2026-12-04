package com.vulinh.service;

import module java.base;

import com.vulinh.config.McpConnectionBanner;
import com.vulinh.config.McpProperties;
import com.vulinh.data.admin.AdminAgent;
import com.vulinh.data.admin.AdminList;
import com.vulinh.data.admin.AdminQuestionDetail;
import com.vulinh.data.admin.AdminQuestionSummary;
import com.vulinh.data.admin.AdminStats;
import com.vulinh.data.admin.QuestionStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.stereotype.Service;

/**
 * Token-free, read-only views of all agents and conversations for the admin API. Snapshots are
 * taken under both state read locks, so their {@code seq} is exactly the last admin event they
 * reflect.
 */
@Service
@RequiredArgsConstructor
public class AdminService {

  private final AgentRegistry agentRegistry;
  private final ConversationService conversationService;
  private final AdminEventBroadcaster events;
  private final McpProperties properties;
  private final McpServerProperties serverProperties;
  private final McpConnectionBanner banner;
  private final Clock clock;

  /** Whole seconds, rounded up, so a positive sub-second setting (such as 500ms) is never 0. */
  public static long seconds(Duration duration) {
    var seconds = duration.toSeconds();

    return duration.toNanosPart() > 0 ? seconds + 1 : seconds;
  }

  public AdminList<AdminAgent> agents() {
    return conversationService.readConsistently(
        () -> {
          var pending = conversationService.pendingCountsForAdmin();
          var eviction = properties.eviction();

          var items =
              agentRegistry.listAgents().stream()
                  .map(
                      agent ->
                          AdminAgent.builder()
                              .id(agent.id())
                              .name(agent.name())
                              .role(agent.role())
                              .lastActivity(agent.lastActivity())
                              // Nothing removes idle agents while cleanup is disabled.
                              .evictsAt(
                                  Boolean.TRUE.equals(eviction.enabled())
                                      ? agent.lastActivity().plus(eviction.agentIdleTimeout())
                                      : null)
                              .pendingIncoming(pending.incoming().getOrDefault(agent.id(), 0))
                              .pendingOutgoing(pending.outgoing().getOrDefault(agent.id(), 0))
                              .build())
                  .toList();

          return AdminList.<AdminAgent>builder()
              .serverTime(clock.instant())
              .seq(events.currentSequence())
              .items(items)
              .build();
        });
  }

  public AdminList<AdminQuestionSummary> questions(UUID from, UUID to, QuestionStatus status) {
    return conversationService.readConsistently(
        () ->
            AdminList.<AdminQuestionSummary>builder()
                .serverTime(clock.instant())
                .seq(events.currentSequence())
                .items(conversationService.listQuestionsForAdmin(from, to, status))
                .build());
  }

  public Optional<AdminQuestionDetail> question(UUID id) {
    return conversationService.findQuestionForAdmin(id);
  }

  public boolean removeAgent(UUID id) {
    return conversationService.removeAgentForAdmin(id);
  }

  public boolean removeQuestion(UUID id) {
    return conversationService.removeQuestionForAdmin(id);
  }

  public AdminStats stats() {
    return conversationService.readConsistently(
        () -> {
          var counts = conversationService.countsForAdmin();
          var eviction = properties.eviction();

          return AdminStats.builder()
              .serverTime(clock.instant())
              .seq(events.currentSequence())
              .runId(events.getRunId())
              .startedAt(events.getStartedAt())
              .agents(
                  AdminStats.Capacity.builder()
                      .count(agentRegistry.listAgents().size())
                      .max(AgentRegistry.MAX_AGENTS)
                      .build())
              .questions(
                  AdminStats.QuestionCapacity.builder()
                      .count(counts.questions())
                      .pending(counts.pending())
                      .answered(counts.answered())
                      .max(ConversationService.MAX_ENTRIES)
                      .build())
              .answers(
                  AdminStats.Capacity.builder()
                      .count(counts.answers())
                      .max(ConversationService.MAX_ENTRIES)
                      .build())
              .perSender(
                  AdminStats.PerSender.builder()
                      .max(ConversationService.MAX_QUESTIONS_PER_SENDER)
                      .highest(counts.highestPerSender())
                      .build())
              .limits(
                  AdminStats.Limits.builder()
                      .maxTextLength(ConversationService.MAX_TEXT_LENGTH)
                      .excerptLength(ConversationService.EXCERPT_LENGTH)
                      .maxNameLength(AgentRegistry.MAX_NAME_LENGTH)
                      .build())
              .eviction(
                  AdminStats.Eviction.builder()
                      .enabled(eviction.enabled())
                      .intervalSeconds(seconds(eviction.interval()))
                      .questionTimeoutSeconds(seconds(eviction.questionTimeout()))
                      .answerRetentionSeconds(seconds(eviction.answerRetention()))
                      .agentIdleTimeoutSeconds(seconds(eviction.agentIdleTimeout()))
                      .build())
              .mcp(
                  AdminStats.Mcp.builder()
                      .protocol(serverProperties.getProtocol().name())
                      .endpoint(banner.endpoint())
                      .toolResultFormat(properties.toolResult().format().name())
                      .build())
              .build();
        });
  }
}
