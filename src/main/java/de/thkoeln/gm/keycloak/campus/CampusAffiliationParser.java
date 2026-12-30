package de.thkoeln.gm.keycloak.campus;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs on every brokered login, hence the index-based scanning instead of split and regexes. */
final class CampusAffiliationParser {

  /** A list, so that every node locks the role mappings of a user in the same order. */
  static final List<String> SUPPORTED_AFFILIATIONS =
      List.of("student", "professor", "employee", "staff", "assistant", "member", "faculty");

  private static final int MAX_SEMESTER = 9;
  private static final Pattern STUDY_PROGRAM_RULE_PATTERN =
      Pattern.compile("([^|=]+)\\|([^|=]+)=(.+)");

  private CampusAffiliationParser() {}

  static CampusAffiliationData parse(
      Collection<String> rawValues, List<StudyProgramPattern> studyProgramPatterns) {
    Set<String> rawAffiliations = new LinkedHashSet<>();
    StudentData student = new StudentData();
    // Only a handful of distinct values are possible, so a list is smaller and faster than a set.
    List<String> affiliationTypes = new ArrayList<>(4);

    for (String rawValue : rawValues) {
      if (rawValue == null || rawValue.isBlank()) {
        continue;
      }

      String value = rawValue.trim();
      if (!rawAffiliations.add(value)) {
        continue;
      }

      int separator = value.indexOf('@');
      if (separator <= 0
          || separator == value.length() - 1
          || value.indexOf('@', separator + 1) >= 0) {
        continue;
      }

      String type = supportedAffiliation(value, separator);
      if (type == null || !hasComponent(value, separator + 1)) {
        continue;
      }

      addIfAbsent(affiliationTypes, type);
      if ("student".equals(type)) {
        String scope = value.substring(separator + 1).trim();
        student.addStudyPrograms(scope, studyProgramPatterns);
        student.addMetadata(scope);
      }
    }

    return new CampusAffiliationData(
        List.copyOf(rawAffiliations),
        List.copyOf(affiliationTypes),
        List.copyOf(student.studyPrograms),
        List.copyOf(student.studyProgramNames),
        List.copyOf(student.degrees),
        List.copyOf(student.poNumbers),
        List.copyOf(student.semesters),
        List.copyOf(student.specializations));
  }

  static List<StudyProgramPattern> parseStudyProgramPatterns(String configuration) {
    List<StudyProgramPattern> patterns = new ArrayList<>();

    for (String line : (configuration == null ? "" : configuration).lines().toList()) {
      String trimmed = line.trim();
      if (trimmed.isEmpty() || trimmed.startsWith("#")) {
        continue;
      }

      Matcher rule = STUDY_PROGRAM_RULE_PATTERN.matcher(trimmed);
      if (!rule.matches()) {
        throw new IllegalArgumentException(
            "Invalid study program pattern '" + trimmed + "'; expected CODE|DISPLAY_NAME=REGEX");
      }

      patterns.add(
          new StudyProgramPattern(
              rule.group(1).trim(),
              rule.group(2).trim(),
              Pattern.compile(rule.group(3).trim(), Pattern.CASE_INSENSITIVE)));
    }

    if (patterns.isEmpty()) {
      throw new IllegalArgumentException("At least one study program pattern is required");
    }
    return List.copyOf(patterns);
  }

  private static String supportedAffiliation(String value, int separator) {
    for (String affiliation : SUPPORTED_AFFILIATIONS) {
      if (affiliation.length() == separator && value.startsWith(affiliation)) {
        return affiliation;
      }
    }
    String type = value.substring(0, separator).trim().toLowerCase(Locale.ROOT);
    int index = SUPPORTED_AFFILIATIONS.indexOf(type);
    return index < 0 ? null : SUPPORTED_AFFILIATIONS.get(index);
  }

  private static boolean hasComponent(String value, int start) {
    for (int index = start; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character > ' ' && character != '.') {
        return true;
      }
    }
    return false;
  }

  private static <T> void addIfAbsent(List<T> values, T value) {
    if (!values.contains(value)) {
      values.add(value);
    }
  }

  private static final class StudentData {
    private final Set<String> studyPrograms = new LinkedHashSet<>(4);
    private final Set<String> studyProgramNames = new LinkedHashSet<>(4);
    private final Set<String> poNumbers = new LinkedHashSet<>(4);
    private final List<String> degrees = new ArrayList<>(2);
    private final List<Integer> semesters = new ArrayList<>(2);
    private final List<String> specializations = new ArrayList<>(1);

    void addStudyPrograms(String scope, List<StudyProgramPattern> patterns) {
      for (int index = 0; index < patterns.size(); index++) {
        StudyProgramPattern pattern = patterns.get(index);
        if (pattern.matches(scope)) {
          studyPrograms.add(pattern.code());
          studyProgramNames.add(pattern.displayName());
        }
      }
    }

    void addMetadata(String scope) {
      boolean afterSemesterMarker = false;
      int start = 0;
      while (start <= scope.length()) {
        int dot = scope.indexOf('.', start);
        int next = dot < 0 ? scope.length() : dot;
        int end = next;
        while (start < end && scope.charAt(start) <= ' ') {
          start++;
        }
        while (start < end && scope.charAt(end - 1) <= ' ') {
          end--;
        }

        addDegree(scope, start, end);
        if (componentEquals(scope, start, end, "SOA")) {
          addIfAbsent(specializations, "SOA");
        }
        if (afterSemesterMarker) {
          addSemester(scope, start, end);
        }
        afterSemesterMarker = componentEquals(scope, start, end, "R");
        start = next + 1;
      }
    }

    /** Accepts BA, MA, BA-n and MA-n, where n is the PO number. */
    private void addDegree(String scope, int start, int end) {
      if (end - start < 2) {
        return;
      }
      char first = scope.charAt(start);
      char second = scope.charAt(start + 1);
      boolean bachelor = first == 'B' || first == 'b';
      boolean master = first == 'M' || first == 'm';
      if (!(bachelor || master) || (second != 'A' && second != 'a')) {
        return;
      }

      int poStart = start + 3;
      boolean hasPoNumber = end - start > 2;
      if (hasPoNumber && (scope.charAt(start + 2) != '-' || !isNumber(scope, poStart, end))) {
        return;
      }
      addIfAbsent(degrees, bachelor ? "BA" : "MA");
      if (hasPoNumber) {
        poNumbers.add(scope.substring(poStart, end));
      }
    }

    /** Accepts n and xn; everything above {@link #MAX_SEMESTER} counts as that semester. */
    private void addSemester(String scope, int start, int end) {
      if (componentStartsWithX(scope, start, end)) {
        start++;
      }
      if (!isNumber(scope, start, end)) {
        return;
      }
      int semester = 0;
      for (int index = start; index < end; index++) {
        semester = Math.min(MAX_SEMESTER, semester * 10 + scope.charAt(index) - '0');
      }
      addIfAbsent(semesters, semester);
    }

    private static boolean componentStartsWithX(String scope, int start, int end) {
      return start < end && (scope.charAt(start) == 'x' || scope.charAt(start) == 'X');
    }

    private static boolean componentEquals(String scope, int start, int end, String expected) {
      return end - start == expected.length()
          && scope.regionMatches(true, start, expected, 0, expected.length());
    }

    private static boolean isNumber(String scope, int start, int end) {
      for (int index = start; index < end; index++) {
        char character = scope.charAt(index);
        if (character < '0' || character > '9') {
          return false;
        }
      }
      return start < end;
    }
  }
}
