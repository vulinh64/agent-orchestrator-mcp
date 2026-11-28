package com.vulinh.service;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;

class AgentToolsTest {

  @Test
  void getInstructionsFallsBackWhenNoInstructionsAreConfigured() {
    var properties = new McpServerProperties();
    var tools = new AgentTools(null, null, properties, null);

    for (var blank : new String[] {null, "", "  \n"}) {
      properties.setInstructions(blank);

      assertEquals(AgentTools.FALLBACK_INSTRUCTIONS, tools.getInstructions());
    }

    properties.setInstructions("Configured guide");

    assertEquals("Configured guide", tools.getInstructions());
  }
}
