package com.vulinh.exception;

/** HTTP 400 {@code bad_request}: a malformed id or filter. */
public final class AdminBadRequestException extends AdminException {

  public AdminBadRequestException(String message) {
    super(message);
  }
}
