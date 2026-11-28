package com.vulinh.utils;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.StringUtils;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TextUtils {

  public static String normalizeText(String text) {
    return StringUtils.normalizeSpace(StringUtils.toRootLowerCase(text));
  }

  /**
   * Returns at most {@code maxLength} leading chars of {@code text}, never splitting a surrogate
   * pair (the excerpt is one char shorter when the cut would fall inside one).
   */
  public static String excerpt(String text, int maxLength) {
    if (text.length() <= maxLength) {
      return text;
    }

    var end = Character.isHighSurrogate(text.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;

    return text.substring(0, end);
  }
}
