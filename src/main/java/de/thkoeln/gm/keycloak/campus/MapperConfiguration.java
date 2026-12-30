package de.thkoeln.gm.keycloak.campus;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * Everything that can be derived once from the settings of a mapper instance. Immutable, because
 * concurrent logins share it.
 */
final class MapperConfiguration {

  private static final Logger LOG = Logger.getLogger(CampusAffiliationMapper.class);
  private static final List<String> KEYS =
      List.of(
          CampusAffiliationMapper.SOURCE_ATTRIBUTE,
          CampusAffiliationMapper.RAW_USER_ATTRIBUTE,
          CampusAffiliationMapper.DERIVED_ATTRIBUTE_PREFIX,
          CampusAffiliationMapper.ROLE_PREFIX,
          CampusAffiliationMapper.STUDY_PROGRAM_PATTERNS);

  /** Unmodified settings in the order of {@link #KEYS}; missing ones are {@code null}. */
  private final String[] settings;

  /** Session attribute that carries the parsed data from one mapper call to the next. */
  final String parsedAffiliationsKey;

  final String sourceAttribute;
  final String rawUserAttribute;
  final String affiliationTypeAttribute;
  final String studyProgramAttribute;
  final String studyProgramNameAttribute;
  final String degreeAttribute;
  final String poAttribute;
  final String semesterAttribute;
  final String specializationAttribute;

  /** Realm role names by affiliation, in the order of the supported affiliations. */
  final List<Map.Entry<String, String>> roleNames;

  final List<StudyProgramPattern> studyProgramPatterns;

  MapperConfiguration(String mapperId, Map<String, String> config) {
    settings = KEYS.stream().map(key -> setting(config, key)).toArray(String[]::new);
    parsedAffiliationsKey = CampusAffiliationMapper.PROVIDER_ID + ".parsed." + mapperId;
    sourceAttribute = valueOrDefault(0, CampusAffiliationMapper.DEFAULT_SOURCE_ATTRIBUTE);
    rawUserAttribute = valueOrDefault(1, CampusAffiliationMapper.DEFAULT_RAW_USER_ATTRIBUTE);

    String prefix = valueOrDefault(2, CampusAffiliationMapper.DEFAULT_ATTRIBUTE_PREFIX);
    affiliationTypeAttribute = prefix + "affiliation-type";
    studyProgramAttribute = prefix + "study-program";
    studyProgramNameAttribute = prefix + "study-program-name";
    degreeAttribute = prefix + "degree";
    poAttribute = prefix + "po";
    semesterAttribute = prefix + "semester";
    specializationAttribute = prefix + "specialization";

    String rolePrefix = valueOrDefault(3, CampusAffiliationMapper.DEFAULT_ROLE_PREFIX);
    roleNames =
        CampusAffiliationParser.SUPPORTED_AFFILIATIONS.stream()
            .map(affiliation -> Map.entry(affiliation, rolePrefix + affiliation))
            .collect(Collectors.toUnmodifiableList());
    studyProgramPatterns = compile(valueOrDefault(4, ""));
  }

  /** Whether this object still represents the given, possibly edited, settings. */
  boolean isFor(Map<String, String> config) {
    for (int index = 0; index < settings.length; index++) {
      if (!Objects.equals(settings[index], setting(config, KEYS.get(index)))) {
        return false;
      }
    }
    return true;
  }

  private static List<StudyProgramPattern> compile(String patterns) {
    try {
      return CampusAffiliationParser.parseStudyProgramPatterns(patterns);
    } catch (IllegalArgumentException exception) {
      LOG.errorf(
          exception,
          "Invalid study program pattern configuration; study programs will not be mapped by %s",
          CampusAffiliationMapper.PROVIDER_ID);
      return List.of();
    }
  }

  private static String setting(Map<String, String> config, String key) {
    return config == null ? null : config.get(key);
  }

  private String valueOrDefault(int index, String defaultValue) {
    String value = settings[index];
    return value == null || value.isBlank() ? defaultValue : value.trim();
  }
}
