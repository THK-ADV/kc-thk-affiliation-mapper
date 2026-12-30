package de.thkoeln.gm.keycloak.campus;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A study program and the regex that detects it in a scope. Rules of the form {@code
 * (^|\.)CODE(\.|$)} only ask whether a dot-separated component equals a literal, so they are
 * answered by a plain string comparison. All other rules run through the regex engine.
 */
final class StudyProgramPattern {

  private static final Pattern LITERAL_COMPONENT =
      Pattern.compile("\\(\\^\\|\\\\\\.\\)([A-Za-z0-9_-]+)\\(\\\\\\.\\|\\$\\)");

  private final String code;
  private final String displayName;
  private final Pattern pattern;

  /** Lower-case component to look for, or {@code null} if the regex is not a literal rule. */
  private final String literalComponent;

  StudyProgramPattern(String code, String displayName, Pattern pattern) {
    if (code.isBlank() || displayName.isBlank()) {
      throw new IllegalArgumentException("Study program code and display name must not be blank");
    }
    this.code = code;
    this.displayName = displayName;
    this.pattern = pattern;
    Matcher literal = LITERAL_COMPONENT.matcher(pattern.pattern());
    this.literalComponent =
        literal.matches() && pattern.flags() == Pattern.CASE_INSENSITIVE
            ? literal.group(1).toLowerCase(Locale.ROOT)
            : null;
  }

  String code() {
    return code;
  }

  String displayName() {
    return displayName;
  }

  boolean matches(String scope) {
    if (literalComponent == null || endsWithUnicodeLineTerminator(scope)) {
      return pattern.matcher(scope).find();
    }

    int length = literalComponent.length();
    int start = 0;
    while (start + length <= scope.length()) {
      int end = start + length;
      if ((end == scope.length() || scope.charAt(end) == '.') && literalAt(scope, start)) {
        return true;
      }
      int dot = scope.indexOf('.', start);
      if (dot < 0) {
        return false;
      }
      start = dot + 1;
    }
    return false;
  }

  /** ASCII-only case folding, like {@link Pattern#CASE_INSENSITIVE}. */
  private boolean literalAt(String scope, int start) {
    for (int index = 0; index < literalComponent.length(); index++) {
      char character = scope.charAt(start + index);
      if (character >= 'A' && character <= 'Z') {
        character += 'a' - 'A';
      }
      if (character != literalComponent.charAt(index)) {
        return false;
      }
    }
    return true;
  }

  /** {@code $} also matches before a trailing line terminator, and trim() keeps these three. */
  private static boolean endsWithUnicodeLineTerminator(String scope) {
    char last = scope.isEmpty() ? 0 : scope.charAt(scope.length() - 1);
    return last == '\u0085' || last == '\u2028' || last == '\u2029';
  }
}
