package com.vulinh.exception;

/** HTTP 429 {@code too_many_requests}: too many admin event streams are already open. */
public final class AdminTooManyRequestsException extends AdminException {

  public AdminTooManyRequestsException(String message) {
    super(message);
  }
}
