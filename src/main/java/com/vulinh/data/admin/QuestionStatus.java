package com.vulinh.data.admin;

import module java.base;

import com.fasterxml.jackson.annotation.JsonValue;

/** Admin view of a retained question's state; serialized in lowercase. */
public enum QuestionStatus {
  PENDING,
  ANSWERED;

  /**
   * Parses {@code pending} or {@code answered} (case-insensitive). Null or blank means no filter
   * and returns null, like the empty {@code from} and {@code to} filters.
   */
  public static QuestionStatus parse(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }

    return Arrays.stream(values())
        .filter(status -> status.value().equalsIgnoreCase(value.trim()))
        .findFirst()
        .orElseThrow(
            () -> new IllegalArgumentException("status must be one of: pending, answered"));
  }

  @JsonValue
  public String value() {
    return name().toLowerCase(Locale.ROOT);
  }
}
