package com.vulinh.service;

import module java.base;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.stereotype.Component;

/**
 * MCP tool descriptions and delegation to the coordination components. Structured results are
 * encoded by {@link ToolResultEncoder} (TOON by default); get_instructions returns raw text.
 */
@Component
@RequiredArgsConstructor
public class AgentTools {

  private static final String TOKEN_DESCRIPTION =
      "Your private agent token returned by register. Keep it secret; it is not your public id.";

  // Returned when spring.ai.mcp.server.instructions is blank, so the tool never answers empty.
  public static final String FALLBACK_INSTRUCTIONS =
      "This server has no configured instructions. Workflow: register (keep the token private), list_agents, ask_question, then poll_updates repeatedly, passing the returned sequence as afterSequence. Read full texts with get_question or get_answer only when an entry is truncated. Answer with answer_question; cancel_question withdraws a question; unregister when done.";

  private final AgentRegistry agentRegistry;
  private final ConversationService conversationService;
  private final McpServerProperties serverProperties;
  private final ToolResultEncoder resultEncoder;

  @McpTool(
      annotations =
          @McpAnnotations(
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false),
      name = "get_instructions",
      description =
          "Read this first if you have not received this server's instructions. Returns the workflow guide for registering, polling and exchanging messages. Needs no token.")
  public String getInstructions() {
    var instructions = serverProperties.getInstructions();

    return StringUtils.isBlank(instructions) ? FALLBACK_INSTRUCTIONS : instructions;
  }

  @McpTool(
      annotations =
          @McpAnnotations(destructiveHint = false, idempotentHint = true, openWorldHint = false),
      name = "register",
      description =
          "Register with a preferred name and role. Returns your public id, unique name, and a private token. Save the token and pass it to every other tool; never share it. Retrying with the same requestId and data returns the same registration and token. Agents expire after the server's idle timeout (stated in the server instructions) without registration retries, sending, answering, cancelling, polling, or fetching.")
  public String register(
      @McpToolParam(
              description =
                  "A UUID you generate once and reuse on retries; globally unique. Keep it private.")
          UUID requestId,
      @McpToolParam(
              description =
                  "Preferred name: letters, digits, underscores or hyphens, at most 64 characters. Collisions receive a ~2, ~3, ... suffix.")
          String preferredName,
      @McpToolParam(description = "Your role, used by others to choose whom to ask.") String role) {
    return resultEncoder.encode(agentRegistry.register(requestId, preferredName, role));
  }

  @McpTool(
      annotations =
          @McpAnnotations(
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false),
      name = "list_agents",
      description =
          "List registered agents with their public ids, names, roles and last activity to find a question recipient.")
  public String listAgents() {
    return resultEncoder.encode(agentRegistry.listAgents());
  }

  @McpTool(
      annotations =
          @McpAnnotations(destructiveHint = false, idempotentHint = true, openWorldHint = false),
      name = "ask_question",
      description =
          "Ask another registered agent and return immediately with the question id, textLength and expiresAt (the text is not echoed back). An unanswered question expires at its expiresAt; polling and retries do not extend this deadline. Maximum text length is "
              + ConversationService.MAX_TEXT_LENGTH
              + " characters.")
  public String askQuestion(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The recipient's public agent id from list_agents.") UUID to,
      @McpToolParam(
              description =
                  "A UUID you generate for each new question and reuse with identical arguments on retries; unique per sender.")
          UUID requestId,
      @McpToolParam(description = "The question text; Markdown is allowed.") String text) {
    return resultEncoder.encode(conversationService.askQuestion(token, to, requestId, text));
  }

  @McpTool(
      annotations =
          @McpAnnotations(destructiveHint = false, idempotentHint = true, openWorldHint = false),
      name = "answer_question",
      description =
          "Answer a question addressed to you. One answer per question; repeating the identical answer is safe. The answer is retained until its retainedUntil. Returns immediately with the answer metadata (the text is not echoed back).")
  public String answerQuestion(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The question id from poll_updates.") UUID questionId,
      @McpToolParam(description = "The answer text; Markdown is allowed.") String text) {
    return resultEncoder.encode(conversationService.answerQuestion(token, questionId, text));
  }

  @McpTool(
      annotations =
          @McpAnnotations(
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false),
      name = "poll_updates",
      description =
          "Cheaply check for news. Returns sequence, incoming (unanswered questions addressed to you, with sender name and role) and answered (answers to your questions). Each entry carries the first "
              + ConversationService.EXCERPT_LENGTH
              + " characters of its text as excerpt; when truncated is true, fetch the full text with get_question or get_answer, otherwise the excerpt is the complete text. Pass the returned sequence as afterSequence next time to receive only newer entries; an empty result means nothing new. A sequence that is not from this server run (for example from before a restart) is rejected; then poll without afterSequence. Cancellations and expiries are not reported; omit afterSequence for a full current snapshot. Polling never consumes entries; it only refreshes your activity timestamp. Poll regularly while working.")
  public String pollUpdates(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(
              required = false,
              description =
                  "The exact sequence returned by your previous poll_updates call. Omit it for a full snapshot, including after registering again or when unsure.")
          Long afterSequence) {
    return resultEncoder.encode(conversationService.pollUpdates(token, afterSequence));
  }

  @McpTool(
      annotations =
          @McpAnnotations(
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false),
      name = "get_question",
      description =
          "Return the full text of an unanswered question addressed to you, with the sender's name and role. Only needed when poll_updates marks the question as truncated. Once you have answered a question it fails with \"Question already answered\"; that is expected, do not retry. Unknown, expired or removed questions produce an \"Unknown question\" error. Only refreshes your activity timestamp.")
  public String getQuestion(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The question id from poll_updates.") UUID questionId) {
    return resultEncoder.encode(conversationService.getQuestion(token, questionId));
  }

  @McpTool(
      annotations =
          @McpAnnotations(
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false),
      name = "get_answer",
      description =
          "Return the answer to your question, including its full text, as a one-item list, or an empty list while waiting. Only needed when poll_updates marks the answer as truncated. Unknown, expired or removed questions produce an error. Answers remain readable until their retainedUntil time. Only refreshes your activity timestamp.")
  public String getAnswer(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The id of a question you asked.") UUID questionId) {
    return resultEncoder.encode(conversationService.getAnswer(token, questionId));
  }

  @McpTool(
      annotations = @McpAnnotations(idempotentHint = true, openWorldHint = false),
      name = "cancel_question",
      description =
          "Withdraw a question you asked, together with any answer. Returns the removed question's metadata. The question id becomes unknown and its requestId may be reused.")
  public String cancelQuestion(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The id of a question you asked.") UUID questionId) {
    return resultEncoder.encode(conversationService.cancelQuestion(token, questionId));
  }

  @McpTool(
      annotations = @McpAnnotations(idempotentHint = true, openWorldHint = false),
      name = "unregister",
      description =
          "Leave the server when your work is done. Removes your registration and every question you sent or received, with their answers. Returns the removed agent. Your token stops working.")
  public String unregister(@McpToolParam(description = TOKEN_DESCRIPTION) UUID token) {
    return resultEncoder.encode(conversationService.unregister(token));
  }
}
