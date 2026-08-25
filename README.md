# Campus Affiliation Mapper

## Zweck

Der Mapper verarbeitet das mehrwertige SAML-Attribut `edupersonsopedtest` beim Login über einen Keycloak Identity Provider. Er speichert die gelieferten Campus-Zugehörigkeiten und leitet daraus Keycloak-Userattribute für Zugehörigkeit, Studiengang, Abschluss, Prüfungsordnung, Fachsemester, Vertiefung und organisatorischen Scope ab. Für unterstützte Zugehörigkeiten synchronisiert er ausserdem passende Realm-Rollen wie `campus-student` oder `campus-employee`.

Beispiel für einen gelieferten Wert:

```text
student@R.3.MA-1.SOA.DSS.F10.FHK
```

Daraus entstehen:

```text
campus-affiliation          = student@R.3.MA-1.SOA.DSS.F10.FHK
campus-affiliation-type     = student
campus-study-program        = DSS
campus-study-program-name   = Digital Sciences
campus-degree               = MA
campus-po                   = 1
campus-semester             = 3
campus-specialization       = SOA
campus-scope                = R.3.MA-1.SOA.DSS.F10.FHK
Realm-Rolle                 = campus-student
```

## JAR bauen

Voraussetzungen sind Java 17 oder neuer und Maven. Build und Tests werden gemeinsam ausgeführt:

```bash
mvn clean verify
```

Die fertige JAR liegt anschliessend unter:

```text
target/campus-affiliation-mapper-1.0.0-SNAPSHOT.jar
```
