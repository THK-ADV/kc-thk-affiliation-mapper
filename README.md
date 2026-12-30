# Campus Affiliation Mapper

## Zweck

Der Mapper verarbeitet das mehrwertige SAML-Attribut `edupersonsopedtest` beim Login über einen Keycloak Identity Provider. Er speichert die gelieferten Campus-Zugehörigkeiten und leitet daraus Keycloak-Userattribute für Zugehörigkeit, Studiengang, Abschluss, Prüfungsordnung, Fachsemester und Vertiefung ab. Für unterstützte Zugehörigkeiten synchronisiert er ausserdem passende Realm-Rollen wie `campus-student` oder `campus-employee`.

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
Realm-Rolle                 = campus-student
```

## JAR bauen

Voraussetzungen sind Java 17 oder neuer und Maven. Build und Tests werden gemeinsam ausgeführt:

```bash
mvn clean verify
```

Die fertige JAR liegt anschliessend unter:

```text
target/campus-affiliation-mapper-1.0.2-SNAPSHOT.jar
```

## Performance

Der Mapper läuft bei jedem Login über den Identity Provider. Beim Ändern des Codes gilt:

- Keycloak hält genau eine Mapper-Instanz pro Server. Sie wird von allen Realms und parallelen Logins geteilt und muss thread-safe sein.
- Der erste Schreibzugriff löst den User aus Keycloaks Cache. Danach kostet jede Rollenprüfung eine eigene SQL-Abfrage. Deshalb werden die Rollen dann einmal gelesen und nur Unterschiede geschrieben. Ausgenommen sind föderierte User (z. B. LDAP), weil dort schon das Lesen der Rollen Realm-Rollen anlegen kann.
- `contextData` wird in die Authentication Session serialisiert. Zwischenergebnisse gehören in die Attribute der `KeycloakSession`.
- Regeln der Form `(^|\.)CODE(\.|$)` werden ohne Regex-Engine ausgewertet und sind damit am schnellsten.

Ein JMH-Benchmark misst Laufzeit und Allokationen der Mapper-Aufrufe eines simulierten Logins, ohne Datenbankzugriffe:

```bash
mvn -Pbenchmark test-compile exec:exec
```

Optionen für JMH lassen sich mit `-Djmh.args="-prof gc -p patterns=6 loginUnchanged"` übergeben.
