package com.vulinh.exception;

/** HTTP 401 {@code unauthorized}: a missing or wrong admin bearer token. */
public final class AdminUnauthorizedException extends AdminException {

  public AdminUnauthorizedException(String message) {
    super(message);
  }
}
