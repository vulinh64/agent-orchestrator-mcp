package com.vulinh.controller;

import com.vulinh.data.admin.AdminError;
import com.vulinh.exception.AdminBadRequestException;
import com.vulinh.exception.AdminException;
import com.vulinh.exception.AdminNotFoundException;
import com.vulinh.exception.AdminTooManyRequestsException;
import com.vulinh.exception.AdminUnauthorizedException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Renders {@link AdminException}s as {@code {"error": ..., "message": ...}}, one handler per
 * status. It is global (not scoped to {@link AdminController}) because {@code AdminAuthFilter} and
 * the admin fallback route resolve exceptions without a handler, and scoped advice does not apply
 * then. It handles only {@link AdminException}s, which only admin code throws, so other Spring MVC
 * errors (405, 406, and 404 outside the admin API) keep Spring's default handling.
 */
@RestControllerAdvice
public class AdminExceptionHandler {

  @ExceptionHandler
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public AdminError badRequest(AdminBadRequestException exception, HttpServletResponse response) {
    return render("bad_request", exception.getMessage(), response);
  }

  @ExceptionHandler
  @ResponseStatus(HttpStatus.UNAUTHORIZED)
  public AdminError unauthorized(
      AdminUnauthorizedException exception, HttpServletResponse response) {
    response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");

    return render("unauthorized", exception.getMessage(), response);
  }

  @ExceptionHandler
  @ResponseStatus(HttpStatus.NOT_FOUND)
  public AdminError notFound(AdminNotFoundException exception, HttpServletResponse response) {
    return render("not_found", exception.getMessage(), response);
  }

  @ExceptionHandler
  @ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
  public AdminError tooManyRequests(
      AdminTooManyRequestsException exception, HttpServletResponse response) {
    return render("too_many_requests", exception.getMessage(), response);
  }

  private static AdminError render(String error, String message, HttpServletResponse response) {
    // A preset content type skips negotiation, so clients that accept only text/event-stream
    // (the event stream) still receive the JSON error.
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);

    return AdminError.builder().error(error).message(message).build();
  }
}
