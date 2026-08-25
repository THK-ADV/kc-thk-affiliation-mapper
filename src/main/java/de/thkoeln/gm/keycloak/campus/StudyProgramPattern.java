package de.thkoeln.gm.keycloak.campus;

import java.util.regex.Pattern;

record StudyProgramPattern(String code, String displayName, Pattern pattern) {

  public StudyProgramPattern {
    if (code.isBlank()) {
      throw new IllegalArgumentException("Study program code must not be blank");
    }
    if (displayName.isBlank()) {
      throw new IllegalArgumentException("Study program display name must not be blank");
    }
  }
}
