package de.thkoeln.gm.keycloak.campus;

import java.util.regex.Pattern;

record StudyProgramPattern(String code, String displayName, Pattern pattern) {

  public StudyProgramPattern {
    if (code.isBlank() || displayName.isBlank()) {
      throw new IllegalArgumentException("Study program code and display name must not be blank");
    }
  }
}
