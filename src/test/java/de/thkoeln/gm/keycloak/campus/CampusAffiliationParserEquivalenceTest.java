package de.thkoeln.gm.keycloak.campus;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Compares the hand-written scanner with the regex based parser it replaced. */
class CampusAffiliationParserEquivalenceTest {

  private static final String RULES =
      """
      IFB|Informatik=(^|\\.)IFB(\\.|$)
      MIB|Medieninformatik=(^|\\.)MIB(\\.|$)
      MIM|Medieninformatik=(^|\\.)mim(\\.|$)
      SK|Kelvin=(^|\\.)SK-1(\\.|$)
      ANY|Contains=IF
      TWO|Two components=(^|\\.)(BA|MA)-\\d+\\.IFB
      END|Only at the end=F10$
      """;

  private static final String[] FRAGMENTS = {
    "student", "STUDENT", "Student", "professor", "member", "student1", "@", "@", "@", ".", ".",
    ".", ".", ".", ".", "R", "r", "R.7", "R.x9", "R.X12", "R.007", "R.99999999999999999999", "x",
    "7", "0", "BA", "ba", "MA-5", "Ma-", "BA-2", "BA-2x", "BA--2", "SOA", "soa", "\u017fOA",
    "IFB", "ifb", "IFBX", "MIB", "MIM", "SK-1", "\u017fk-1", "s\u212a-1", "F10", "FHK", " ", "\t",
    "\n", "\r\n", "\u0085", "\u2028", "\u2029", "\u2003", "\u0000", "\u0661", "-", "\u0130"
  };

  private final List<StudyProgramPattern> patterns =
      CampusAffiliationParser.parseStudyProgramPatterns(RULES);
  private final List<Pattern> regexes =
      RULES
          .lines()
          .map(rule -> rule.substring(rule.indexOf('=') + 1))
          .map(regex -> Pattern.compile(regex, Pattern.CASE_INSENSITIVE))
          .toList();

  @Test
  void derivesTheSameDataAsTheRegexImplementation() {
    Random random = new Random(42);
    int withStudyProgram = 0;
    int withSemester = 0;

    for (int round = 0; round < 200_000; round++) {
      List<String> values = new ArrayList<>();
      for (int count = random.nextInt(4); count >= 0; count--) {
        StringBuilder value = new StringBuilder(random.nextInt(3) > 0 ? "student@" : "");
        for (int length = random.nextInt(9); length > 0; length--) {
          value.append(FRAGMENTS[random.nextInt(FRAGMENTS.length)]);
        }
        values.add(value.toString());
      }

      CampusAffiliationData expected = parseWithRegexes(values);
      assertThat(CampusAffiliationParser.parse(values, patterns))
          .as("%s", values)
          .isEqualTo(expected);
      withStudyProgram += expected.studyPrograms().isEmpty() ? 0 : 1;
      withSemester += expected.semesters().isEmpty() ? 0 : 1;
    }

    assertThat(withStudyProgram).isGreaterThan(5_000);
    assertThat(withSemester).isGreaterThan(5_000);
  }

  private CampusAffiliationData parseWithRegexes(List<String> rawValues) {
    Set<String> rawAffiliations = new LinkedHashSet<>();
    Set<String> types = new LinkedHashSet<>();
    Set<String> studyPrograms = new LinkedHashSet<>();
    Set<String> studyProgramNames = new LinkedHashSet<>();
    Set<String> degrees = new LinkedHashSet<>();
    Set<String> poNumbers = new LinkedHashSet<>();
    Set<Integer> semesters = new LinkedHashSet<>();
    Set<String> specializations = new LinkedHashSet<>();

    for (String rawValue : rawValues) {
      if (rawValue.isBlank()) {
        continue;
      }
      String value = rawValue.trim();
      rawAffiliations.add(value);
      int separator = value.indexOf('@');
      if (separator <= 0
          || separator != value.lastIndexOf('@')
          || separator == value.length() - 1) {
        continue;
      }

      String type = value.substring(0, separator).trim().toLowerCase(Locale.ROOT);
      String scope = value.substring(separator + 1).trim();
      String[] components = scope.split("\\.");
      boolean hasComponent = false;
      for (int index = 0; index < components.length; index++) {
        components[index] = components[index].trim();
        hasComponent |= !components[index].isEmpty();
      }
      if (!hasComponent || !CampusAffiliationParser.SUPPORTED_AFFILIATIONS.contains(type)) {
        continue;
      }
      types.add(type);
      if (!"student".equals(type)) {
        continue;
      }

      for (int index = 0; index < regexes.size(); index++) {
        if (regexes.get(index).matcher(scope).find()) {
          studyPrograms.add(patterns.get(index).code());
          studyProgramNames.add(patterns.get(index).displayName());
        }
      }
      for (int index = 0; index < components.length; index++) {
        String component = components[index];
        Matcher degree =
            Pattern.compile("^(BA|MA)(?:-(\\d+))?$", Pattern.CASE_INSENSITIVE).matcher(component);
        if (degree.matches()) {
          degrees.add(degree.group(1).toUpperCase(Locale.ROOT));
          if (degree.group(2) != null) {
            poNumbers.add(degree.group(2));
          }
        }
        if ("SOA".equals(component.toUpperCase(Locale.ROOT))) {
          specializations.add("SOA");
        }
        if ("R".equalsIgnoreCase(component)
            && index + 1 < components.length
            && components[index + 1].matches("(?i)^(\\d+|x\\d+)$")) {
          String semester = components[index + 1].replaceFirst("(?i)^x", "");
          semesters.add(new BigInteger(semester).min(BigInteger.valueOf(9)).intValue());
        }
      }
    }

    return new CampusAffiliationData(
        List.copyOf(rawAffiliations),
        List.copyOf(types),
        List.copyOf(studyPrograms),
        List.copyOf(studyProgramNames),
        List.copyOf(degrees),
        List.copyOf(poNumbers),
        List.copyOf(semesters),
        List.copyOf(specializations));
  }
}
