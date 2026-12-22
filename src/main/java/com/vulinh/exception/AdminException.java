package com.vulinh.exception;

/**
 * An admin API error. Each subclass stands for one HTTP status, which {@code AdminExceptionHandler}
 * applies with {@code @ResponseStatus} while rendering {@code AdminError}. Thrown by the admin
 * controller and resolved for {@code AdminAuthFilter} through Spring's handler exception resolver,
 * so both produce the same error shape. Only admin code throws it, so the global exception handler
 * never touches MCP or other endpoints.
 */
public abstract sealed class AdminException extends RuntimeException
    permits AdminBadRequestException,
        AdminNotFoundException,
        AdminTooManyRequestsException,
        AdminUnauthorizedException {

  protected AdminException(String message) {
    super(message);
  }
}
