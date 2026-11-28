package com.vulinh.service;

import module java.base;

import com.vulinh.data.Agent;
import com.vulinh.data.Answer;
import com.vulinh.data.PendingQuestion;
import com.vulinh.data.Question;
import com.vulinh.data.Registration;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** MCP tool descriptions and delegation to the coordination components. */
@Component
@RequiredArgsConstructor
public class AgentTools {

  private static final String TOKEN_DESCRIPTION =
      "Your private agent token returned by register. Keep it secret; it is not your public id.";

  private final AgentRegistry agentRegistry;
  private final ConversationService conversationService;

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
          "Ask another registered agent and return immediately with the question, including its id and expiresAt. Unanswered questions expire after the configured question timeout (default 10 minutes); polling and retries do not extend this deadline. Maximum text length is 32768 characters.")
  public Question askQuestion(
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
          "Answer a question addressed to you. One answer per question; repeating the identical answer is safe. The answer is retained for the configured answer retention (default 10 minutes, see retainedUntil). Returns immediately.")
  public Answer answerQuestion(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The question id from poll_question.") UUID questionId,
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
      name = "poll_question",
      description =
          "Return all unanswered questions addressed to you immediately, with the sender's name and role, or an empty list. Polling never consumes questions; it only refreshes your activity timestamp. Poll regularly while working.")
  public List<PendingQuestion> pollQuestion(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token) {
    return conversationService.pollQuestion(token);
  }

  @McpTool(
      annotations =
          @McpAnnotations(
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false),
      name = "poll_answer",
      description =
          "Return the answer to your question immediately as a one-item list, or an empty list while waiting. Unknown, expired or removed questions produce an error. Answers remain pollable until their retainedUntil time. Polling only refreshes your activity timestamp.")
  public List<Answer> pollAnswer(
      @McpToolParam(description = TOKEN_DESCRIPTION) UUID token,
      @McpToolParam(description = "The id of a question you asked.") UUID questionId) {
    return conversationService.pollAnswer(token, questionId);
  }

  @McpTool(
      annotations = @McpAnnotations(idempotentHint = true, openWorldHint = false),
      name = "cancel_question",
      description =
          "Withdraw a question you asked, together with any answer. Returns the removed question. The question id becomes unknown and its requestId may be reused.")
  public Question cancelQuestion(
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
