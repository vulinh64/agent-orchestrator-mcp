package com.vulinh.controller;

import module java.base;

import com.vulinh.data.admin.AdminAgent;
import com.vulinh.data.admin.AdminList;
import com.vulinh.data.admin.AdminQuestionDetail;
import com.vulinh.data.admin.AdminQuestionSummary;
import com.vulinh.data.admin.AdminStats;
import com.vulinh.data.admin.QuestionStatus;
import com.vulinh.exception.AdminBadRequestException;
import com.vulinh.exception.AdminException;
import com.vulinh.exception.AdminNotFoundException;
import com.vulinh.service.AdminEventBroadcaster;
import com.vulinh.service.AdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Admin API over all agents and conversations: reads, the event stream, and removals.
 * Authentication is enforced by {@code AdminAuthFilter}; responses never contain agent tokens or
 * request IDs. Errors are thrown as {@link AdminException} and rendered by {@link
 * AdminExceptionHandler}.
 */
@RestController
@RequestMapping(path = "/api/admin", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class AdminController {

  private static final Pattern CANONICAL_UUID =
      Pattern.compile(
          "\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}");

  private final AdminService adminService;
  private final AdminEventBroadcaster events;

  @GetMapping("/agents")
  public AdminList<AdminAgent> agents() {
    return adminService.agents();
  }

  @GetMapping("/questions")
  public AdminList<AdminQuestionSummary> questions(
      @RequestParam(required = false) String from,
      @RequestParam(required = false) String to,
      @RequestParam(required = false) String status) {
    return adminService.questions(
        parseUuid(from, "from"), parseUuid(to, "to"), parseStatus(status));
  }

  @GetMapping("/questions/{id}")
  public AdminQuestionDetail question(@PathVariable String id) {
    return adminService
        .question(parseUuid(id, "id"))
        .orElseThrow(() -> new AdminNotFoundException("Unknown question: %s".formatted(id)));
  }

  @GetMapping("/stats")
  public AdminStats stats() {
    return adminService.stats();
  }

  /** Removes an agent and its conversations; emits agent-unregistered with by=admin. */
  @DeleteMapping("/agents/{id}")
  public ResponseEntity<Void> removeAgent(@PathVariable String id) {
    if (!adminService.removeAgent(parseUuid(id, "id"))) {
      throw new AdminNotFoundException("Unknown agent: %s".formatted(id));
    }

    return ResponseEntity.noContent().build();
  }

  /** Removes a question and any answer; emits question-cancelled with by=admin. */
  @DeleteMapping("/questions/{id}")
  public ResponseEntity<Void> removeQuestion(@PathVariable String id) {
    if (!adminService.removeQuestion(parseUuid(id, "id"))) {
      throw new AdminNotFoundException("Unknown question: %s".formatted(id));
    }

    return ResponseEntity.noContent().build();
  }

  @GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter events() {
    return events.subscribe();
  }

  private static UUID parseUuid(String value, String name) {
    if (value == null || value.isBlank()) {
      return null;
    }

    var trimmed = value.trim();

    // UUID.fromString also accepts short forms such as 1-2-3-4-5; ids are always canonical.
    if (!CANONICAL_UUID.matcher(trimmed).matches()) {
      throw new AdminBadRequestException("%s must be a UUID".formatted(name));
    }

    return UUID.fromString(trimmed);
  }

  private static QuestionStatus parseStatus(String value) {
    try {
      return QuestionStatus.parse(value);
    } catch (IllegalArgumentException exception) {
      throw new AdminBadRequestException(exception.getMessage());
    }
  }
}
