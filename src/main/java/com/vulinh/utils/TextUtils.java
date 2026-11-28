package com.vulinh.utils;

import module java.base;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.StringUtils;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TextUtils {

  public static String normalizeText(String text) {
    return StringUtils.normalizeSpace(StringUtils.toRootLowerCase(text));
  }

  /** Describes a duration in words, e.g. {@code PT1M30S} as "1 minute 30 seconds". */
  public static String describe(Duration duration) {
    var parts = new ArrayList<String>();

    addUnit(parts, duration.toDaysPart(), "day");
    addUnit(parts, duration.toHoursPart(), "hour");
    addUnit(parts, duration.toMinutesPart(), "minute");
    addUnit(parts, duration.toSecondsPart(), "second");
    addUnit(parts, duration.toMillisPart(), "millisecond");
    addUnit(parts, duration.toNanosPart() / 1_000 % 1_000, "microsecond");
    addUnit(parts, duration.toNanosPart() % 1_000, "nanosecond");

    return parts.isEmpty() ? duration.toString() : String.join(" ", parts);
  }

  /**
   * Returns at most {@code maxLength} leading chars of {@code text}, never splitting a surrogate
   * pair (the excerpt is one char shorter when the cut would fall inside one).
   */
  public static String excerpt(String text, int maxLength) {
    if (maxLength <= 0) {
      return "";
    }

    if (text.length() <= maxLength) {
      return text;
    }

    var end = Character.isHighSurrogate(text.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;

    return text.substring(0, end);
  }

  private static void addUnit(List<String> parts, long amount, String unit) {
    if (amount > 0) {
      parts.add(amount + " " + unit + (amount == 1 ? "" : "s"));
    }
  }
}
