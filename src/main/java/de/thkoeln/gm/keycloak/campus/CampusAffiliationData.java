package de.thkoeln.gm.keycloak.campus;

import java.util.List;

record CampusAffiliationData(
    List<String> rawAffiliations,
    List<String> affiliationTypes,
    List<String> studyPrograms,
    List<String> studyProgramNames,
    List<String> degrees,
    List<String> poNumbers,
    List<String> semesters,
    List<String> specializations,
    List<String> scopes) {}
