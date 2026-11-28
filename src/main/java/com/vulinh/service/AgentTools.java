package com.vulinh.service;

import module java.base;

import com.vulinh.data.Agent;
import com.vulinh.data.Answer;
import com.vulinh.data.ConversationSnapshot;
import com.vulinh.data.PendingQuestion;
import com.vulinh.data.Registration;
import com.vulinh.data.SentAnswer;
import com.vulinh.data.SentQuestion;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.stereotype.Component;

/** MCP tool descriptions and delegation to the coordination components. */
@Component
@RequiredArgsConstructor
public class AgentTools {

  private static final String TOKEN_DESCRIPTION =
      "Your private agent token returned by register. Keep it secret; it is not your public id.";

  private final AgentRegistry agentRegistry;
  private final ConversationService conversationService;
  private final McpServerProperties serverProperties;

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
    return serverProperties.getInstructions();
  }

  @McpTool(
      annotations =
          @McpAnnotations(destructiveHint = false, idempotentHint = true, openWorldHint = false),
      name = "register",
      description =
          "Register with a preferred name and role. Returns your public id, unique name, and a private token. Save the token and pass it to every other tool; never share it. Retrying with the same requestId and data returns the same registration and token. Agents expire after the configured idle timeout (default 10 minutes) without registration retries, sending, answering, cancelling, or polling.")
  public Registration register(
      @McpToolParam(
              description =
                  "A UUID you generate once and reuse on retries; globally unique. Keep it private.")
          UUID requestId,
      @McpToolParam(
              description =
                  "Preferred name: letters, digits, underscores or hyphens, at most 64 characters. Collisions receive a ~2, ~3, ... suffix.")
          String preferredName,
      @McpToolParam(description = "Your role, used by others to choose whom to ask.") String role) {
    return agentRegistry.register(requestId, preferredName, role);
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
  public List<Agent> listAgents() {
    return agentRegistry.listAgents();
  }

  @McpTool(
      annotations =
          @McpAnnotations(destructiveHint = false, idempotentHint = true, openWorldHint = false),
      name = "ask_question",
      description =
          "Ask another registered agent and return immediately with the question id, textLength and expiresAt (the text is not echoed back). Unanswered questions expire after the configured question timeout (default 10 minutes); polling and retries do not extend this deadline. Maximum text length is "
              + ConversationService.MAX_TEXT_LENGTH
              + " characters.")
  public SentQuestion askQuestion(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The recipient's public agent id from list_agents.") UUID to,
      @McpToolParam(
              description =
                  "A UUID you generate for each new question and reuse with identical arguments on retries; unique per sender.")
          UUID requestId,
      @McpToolParam(description = "The question text; Markdown is allowed.") String text) {
    return conversationService.askQuestion(token, to, requestId, text);
  }

  @McpTool(
      annotations =
          @McpAnnotations(destructiveHint = false, idempotentHint = true, openWorldHint = false),
      name = "answer_question",
      description =
          "Answer a question addressed to you. One answer per question; repeating the identical answer is safe. The answer is retained for the configured answer retention (default 10 minutes, see retainedUntil). Returns immediately with the answer metadata (the text is not echoed back).")
  public SentAnswer answerQuestion(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The question id from poll_updates.") UUID questionId,
      @McpToolParam(description = "The answer text; Markdown is allowed.") String text) {
    return conversationService.answerQuestion(token, questionId, text);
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
  public ConversationSnapshot pollUpdates(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(
              required = false,
              description =
                  "The exact sequence returned by your previous poll_updates call. Omit it for a full snapshot, including after registering again or when unsure.")
          Long afterSequence) {
    return conversationService.pollUpdates(token, afterSequence);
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
          "Return the full text of a question addressed to you, with the sender's name and role. Only needed when poll_updates marks the question as truncated. Unknown, expired or removed questions produce an error. Only refreshes your activity timestamp.")
  public PendingQuestion getQuestion(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The question id from poll_updates.") UUID questionId) {
    return conversationService.getQuestion(token, questionId);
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
  public List<Answer> getAnswer(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The id of a question you asked.") UUID questionId) {
    return conversationService.getAnswer(token, questionId);
  }

  @McpTool(
      annotations = @McpAnnotations(idempotentHint = true, openWorldHint = false),
      name = "cancel_question",
      description =
          "Withdraw a question you asked, together with any answer. Returns the removed question's metadata. The question id becomes unknown and its requestId may be reused.")
  public SentQuestion cancelQuestion(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The id of a question you asked.") UUID questionId) {
    return conversationService.cancelQuestion(token, questionId);
  }

  @McpTool(
      annotations = @McpAnnotations(idempotentHint = true, openWorldHint = false),
      name = "unregister",
      description =
          "Leave the server when your work is done. Removes your registration and every question you sent or received, with their answers. Returns the removed agent. Your token stops working.")
  public Agent unregister(@McpToolParam(description = TOKEN_DESCRIPTION) UUID token) {
    return conversationService.unregister(token);
  }
}
