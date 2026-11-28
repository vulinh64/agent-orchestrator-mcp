package com.vulinh.config;

import module java.base;

import com.vulinh.service.ConversationService;
import com.vulinh.utils.TextUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

/**
 * Fills the {@code {token}} placeholders in {@code spring.ai.mcp.server.instructions} with the
 * parsed eviction durations and the service limits before the MCP server reads them, so agents see
 * the effective values ("10 minutes", not a raw configuration string).
 */
@Component
@RequiredArgsConstructor
public class McpInstructionsRenderer implements BeanPostProcessor {

  private static final String TOON_DESCRIPTION =
      "encoded as TOON, a compact form of JSON: \"key: value\" lines, indentation for nesting, and \"name[N]{a,b}:\" followed by N rows of comma-separated values (quoted when needed)";

  // Resolved lazily: post-processors are created before ordinary beans.
  private final ObjectProvider<McpEvictionProperties> evictionProperties;
  private final ObjectProvider<McpToolResultProperties> toolResultProperties;

  @Override
  public Object postProcessBeforeInitialization(Object bean, String beanName) {
    if (bean instanceof McpServerProperties properties && properties.getInstructions() != null) {
      properties.setInstructions(render(properties.getInstructions()));
    }

    return bean;
  }

  public String render(String template) {
    var eviction = evictionProperties.getObject();
    var resultFormat =
        switch (toolResultProperties.getObject().format()) {
          case JSON -> "encoded as JSON";
          case TOON -> TOON_DESCRIPTION;
        };

    return template
        .replace("{questionTimeout}", TextUtils.describe(eviction.questionTimeout()))
        .replace("{answerRetention}", TextUtils.describe(eviction.answerRetention()))
        .replace("{agentIdleTimeout}", TextUtils.describe(eviction.agentIdleTimeout()))
        .replace("{excerptLength}", String.valueOf(ConversationService.EXCERPT_LENGTH))
        .replace("{maxTextLength}", String.valueOf(ConversationService.MAX_TEXT_LENGTH))
        .replace("{resultFormat}", resultFormat);
  }
}
