package de.thkoeln.gm.keycloak.campus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class CampusAffiliationParserTest {

  static final String STUDY_PROGRAM_PATTERN_CONFIGURATION =
      """
      IFB|Informatik=(^|\\.)IFB(\\.|$)
      MIB|Medieninformatik=(^|\\.)MIB(\\.|$)
      MIM|Medieninformatik=(^|\\.)MIM(\\.|$)
      DSS|Digital Sciences=(^|\\.)DSS(\\.|$)
      ITM|IT-Management=(^|\\.)ITM(\\.|$)
      WII|Wirtschaftsinformatik=(^|\\.)WII(\\.|$)
      """;

  private final List<StudyProgramPattern> studyProgramPatterns =
      CampusAffiliationParser.parseStudyProgramPatterns(STUDY_PROGRAM_PATTERN_CONFIGURATION);

  @Test
  void parsesComputerScienceBachelorPo2InSemesterSeven() {
    CampusAffiliationData data =
        CampusAffiliationParser.parse(
            List.of(
                "student@BA.IFB.IFB.F10.FHK",
                "student@IFB.IFB.F10.FHK",
                "student@IFB.F10.FHK",
                "student@F10.FHK",
                "student1@F10.FHK",
                "student@FHK",
                "student1@FHK",
                "student@BA-2.IFB.IFB.F10.FHK",
                "member@FHK",
                "assistant@INF.F10.FHK",
                "assistant@F10.FHK",
                "assistant@FHK",
                "student@R.7.BA.IFB.IFB.F10.FHK",
                "student@R.7.BA-2.IFB.IFB.F10.FHK"),
            studyProgramPatterns);

    assertThat(data.affiliationTypes()).containsExactly("student", "member", "assistant");
    assertThat(data.studyPrograms()).containsExactly("IFB");
    assertThat(data.studyProgramNames()).containsExactly("Informatik");
    assertThat(data.degrees()).containsExactly("BA");
    assertThat(data.poNumbers()).containsExactly("2");
    assertThat(data.semesters()).containsExactly("7");
    assertThat(data.rawAffiliations()).contains("student1@F10.FHK", "student1@FHK");
    assertThat(data.affiliationTypes()).doesNotContain("student1");
  }

  @Test
  void parsesMediaInformaticsPo4AboveSemesterNine() {
    CampusAffiliationData data =
        CampusAffiliationParser.parse(
            List.of(
                "student@BA.MIB.MIF.F10.FHK",
                "student@MIB.MIF.F10.FHK",
                "student@BA-4.MIB.MIF.F10.FHK",
                "student@R.x9.BA.MIB.MIF.F10.FHK",
                "student@R.x9.BA-4.MIB.MIF.F10.FHK"),
            studyProgramPatterns);

    assertThat(data.affiliationTypes()).containsExactly("student");
    assertThat(data.studyPrograms()).containsExactly("MIB");
    assertThat(data.studyProgramNames()).containsExactly("Medieninformatik");
    assertThat(data.degrees()).containsExactly("BA");
    assertThat(data.poNumbers()).containsExactly("4");
    assertThat(data.semesters()).containsExactly(">9");
  }

  @Test
  void recognizesOnlyConfiguredAffiliationTypes() {
    CampusAffiliationData data =
        CampusAffiliationParser.parse(
            List.of(
                "professor@CIDE.F10.FHK",
                "employee@CIDE.F10.FHK",
                "faculty@INF.F10.FHK",
                "staff@F10.FHK",
                "unknown@FHK"),
            studyProgramPatterns);

    assertThat(data.affiliationTypes())
        .containsExactly("professor", "employee", "faculty", "staff");
    assertThat(data.rawAffiliations()).contains("unknown@FHK");
  }

  @Test
  void keepsMalformedValuesRawButDoesNotDeriveData() {
    CampusAffiliationData data =
        CampusAffiliationParser.parse(
            List.of("broken", "student@", "@FHK", "student@F10@FHK"), studyProgramPatterns);

    assertThat(data.rawAffiliations()).hasSize(4);
    assertThat(data.affiliationTypes()).isEmpty();
    assertThat(data.studyPrograms()).isEmpty();
  }

  @Test
  void supportsConfigurableStudyProgramPatterns() {
    List<StudyProgramPattern> patterns =
        CampusAffiliationParser.parseStudyProgramPatterns(
            """
            # canonical name = scope regex
            DATA-SCIENCE|Data Science=(^|\\.)DSB(\\.|$)
            """);

    CampusAffiliationData data =
        CampusAffiliationParser.parse(List.of("student@BA-1.DSB.INF.F10.FHK"), patterns);

    assertThat(data.studyPrograms()).containsExactly("DATA-SCIENCE");
    assertThat(data.studyProgramNames()).containsExactly("Data Science");
    assertThat(data.poNumbers()).containsExactly("1");
  }

  @Test
  void rejectsInvalidStudyProgramConfiguration() {
    assertThatThrownBy(
            () -> CampusAffiliationParser.parseStudyProgramPatterns("IFB=(^|\\.)IFB(\\.|$)"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("CODE|DISPLAY_NAME=REGEX");

    assertThatThrownBy(() -> CampusAffiliationParser.parseStudyProgramPatterns(""))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("At least one study program pattern");
  }
}
