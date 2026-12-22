package com.vulinh.exception;

/** HTTP 404 {@code not_found}: an unknown id or path, or a disabled admin API. */
public final class AdminNotFoundException extends AdminException {

  public AdminNotFoundException(String message) {
    super(message);
  }
}
