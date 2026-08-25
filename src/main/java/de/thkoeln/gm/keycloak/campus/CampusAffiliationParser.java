package de.thkoeln.gm.keycloak.campus;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CampusAffiliationParser {

  public static final Set<String> SUPPORTED_AFFILIATIONS =
      Set.of("student", "professor", "employee", "staff", "assistant", "member", "faculty");

  public static final String DEFAULT_STUDY_PROGRAM_PATTERNS =
      """
      IFB|Informatik=(^|\\.)IFB(\\.|$)
      MIB|Medieninformatik=(^|\\.)MIB(\\.|$)
      MIM|Medieninformatik=(^|\\.)MIM(\\.|$)
      DSS|Digital Sciences=(^|\\.)DSS(\\.|$)
      ITM|IT-Management=(^|\\.)ITM(\\.|$)
      WII|Wirtschaftsinformatik=(^|\\.)WII(\\.|$)
      """
          .strip();

  private static final Pattern DEGREE_PATTERN =
      Pattern.compile("^(BA|MA)(?:-(\\d+))?$", Pattern.CASE_INSENSITIVE);
  private static final Pattern SEMESTER_PATTERN =
      Pattern.compile("^(\\d+|x\\d+)$", Pattern.CASE_INSENSITIVE);
  private static final Pattern SCOPE_SEPARATOR_PATTERN = Pattern.compile("\\.");
  private static final Set<String> SUPPORTED_SPECIALIZATIONS = Set.of("SOA");

  private CampusAffiliationParser() {}

  public static CampusAffiliationData parse(
      Collection<String> rawValues, List<StudyProgramPattern> studyProgramPatterns) {
    LinkedHashSet<String> rawAffiliations = new LinkedHashSet<>();
    LinkedHashSet<String> affiliationTypes = new LinkedHashSet<>();
    LinkedHashSet<String> studyPrograms = new LinkedHashSet<>();
    LinkedHashSet<String> studyProgramNames = new LinkedHashSet<>();
    LinkedHashSet<String> degrees = new LinkedHashSet<>();
    LinkedHashSet<String> poNumbers = new LinkedHashSet<>();
    LinkedHashSet<String> semesters = new LinkedHashSet<>();
    LinkedHashSet<String> specializations = new LinkedHashSet<>();
    LinkedHashSet<String> scopes = new LinkedHashSet<>();

    if (rawValues == null) {
      rawValues = List.of();
    }

    for (String rawValue : rawValues) {
      if (rawValue == null || rawValue.isBlank()) {
        continue;
      }

      String normalizedRawValue = rawValue.trim();
      rawAffiliations.add(normalizedRawValue);

      int separator = normalizedRawValue.indexOf('@');
      if (separator <= 0
          || separator != normalizedRawValue.lastIndexOf('@')
          || separator == normalizedRawValue.length() - 1) {
        continue;
      }

      String type = normalizedRawValue.substring(0, separator).trim().toLowerCase(Locale.ROOT);
      String scope = normalizedRawValue.substring(separator + 1).trim();
      String[] components = SCOPE_SEPARATOR_PATTERN.split(scope);
      boolean hasComponent = false;
      for (int index = 0; index < components.length; index++) {
        components[index] = components[index].trim();
        hasComponent |= !components[index].isEmpty();
      }
      if (!hasComponent || !SUPPORTED_AFFILIATIONS.contains(type)) {
        continue;
      }

      affiliationTypes.add(type);
      scopes.add(scope);

      if (!"student".equals(type)) {
        continue;
      }

      extractStudyPrograms(scope, studyProgramPatterns, studyPrograms, studyProgramNames);
      extractStudentMetadata(components, degrees, poNumbers, semesters, specializations);
    }

    return new CampusAffiliationData(
        List.copyOf(rawAffiliations),
        List.copyOf(affiliationTypes),
        List.copyOf(studyPrograms),
        List.copyOf(studyProgramNames),
        List.copyOf(degrees),
        List.copyOf(poNumbers),
        List.copyOf(semesters),
        List.copyOf(specializations),
        List.copyOf(scopes));
  }

  public static List<StudyProgramPattern> parseStudyProgramPatterns(String configuration) {
    String effectiveConfiguration =
        configuration == null || configuration.isBlank()
            ? DEFAULT_STUDY_PROGRAM_PATTERNS
            : configuration;
    List<StudyProgramPattern> patterns = new ArrayList<>();

    for (String line : effectiveConfiguration.lines().toList()) {
      String trimmed = line.trim();
      if (trimmed.isEmpty() || trimmed.startsWith("#")) {
        continue;
      }

      int separator = trimmed.indexOf('=');
      int displayNameSeparator = trimmed.indexOf('|');
      if (displayNameSeparator <= 0
          || displayNameSeparator == separator - 1
          || displayNameSeparator != trimmed.lastIndexOf('|', separator)
          || separator <= displayNameSeparator
          || separator == trimmed.length() - 1) {
        throw new IllegalArgumentException(
            "Invalid study program pattern '" + trimmed + "'; expected CODE|DISPLAY_NAME=REGEX");
      }

      String code = trimmed.substring(0, displayNameSeparator).trim();
      String displayName = trimmed.substring(displayNameSeparator + 1, separator).trim();
      String regex = trimmed.substring(separator + 1).trim();
      patterns.add(
          new StudyProgramPattern(
              code, displayName, Pattern.compile(regex, Pattern.CASE_INSENSITIVE)));
    }

    if (patterns.isEmpty()) {
      throw new IllegalArgumentException("At least one study program pattern is required");
    }
    return List.copyOf(patterns);
  }

  private static void extractStudyPrograms(
      String scope,
      List<StudyProgramPattern> patterns,
      Set<String> studyPrograms,
      Set<String> studyProgramNames) {
    for (StudyProgramPattern pattern : patterns) {
      if (pattern.pattern().matcher(scope).find()) {
        studyPrograms.add(pattern.code());
        studyProgramNames.add(pattern.displayName());
      }
    }
  }

  private static void extractStudentMetadata(
      String[] components,
      Set<String> degrees,
      Set<String> poNumbers,
      Set<String> semesters,
      Set<String> specializations) {
    for (int index = 0; index < components.length; index++) {
      String component = components[index];
      String normalizedComponent = component.toUpperCase(Locale.ROOT);

      Matcher degreeMatcher = DEGREE_PATTERN.matcher(component);
      if (degreeMatcher.matches()) {
        degrees.add(degreeMatcher.group(1).toUpperCase(Locale.ROOT));
        if (degreeMatcher.group(2) != null) {
          poNumbers.add(degreeMatcher.group(2));
        }
      }

      if (SUPPORTED_SPECIALIZATIONS.contains(normalizedComponent)) {
        specializations.add(normalizedComponent);
      }

      if ("R".equalsIgnoreCase(component) && index + 1 < components.length) {
        String semester = components[index + 1];
        if (SEMESTER_PATTERN.matcher(semester).matches()) {
          semesters.add(normalizeSemester(semester));
        }
      }
    }
  }

  private static String normalizeSemester(String semester) {
    if (semester.regionMatches(true, 0, "x", 0, 1)) {
      return ">" + semester.substring(1);
    }
    return semester;
  }
}
