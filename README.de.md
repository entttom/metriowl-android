# MetriOwl für Android

Die Begleit-App für Teams, die [MetriOwl](https://metriowl.com) nutzen: Reviews und Support-Konversationen
beantworten, Entwürfe freigeben, die Zahlen des Tages sehen und Apps durchsuchen. Die
Verwaltung bleibt in der Weboberfläche.

Kotlin und Jetpack Compose für Telefone, Tablets und Faltgeräte ab Android 13 (API 33).
Vor der Anmeldung im Browser prüft die App über `GET /api/v1/meta`, ob die Instanz mindestens API-Stand 1 und
`device-sign-in` meldet. Der Funktionsumfang hängt von den Berechtigungen und Fähigkeiten der Instanz ab.

**Stand:** Entwicklungsversion, noch nicht im Play Store. Der Standard-Build braucht zum Kompilieren keine Zugangsdaten.
Zum Anmelden ist eine passende Instanz erforderlich. Push und Feedback an den Hersteller müssen separat eingerichtet werden.

[English](README.md)

## Bauen und prüfen

Benötigt werden JDK 21, Android SDK 36 und Build Tools 36.0.0. Zugangsdaten sind nicht erforderlich:

```sh
python3 contract/check.py
./gradlew --no-daemon :app:assembleDebug testDebugUnitTest :app:assembleDebugAndroidTest :app:lintDebug
```

Der Befehl führt die JVM- und Robolectric-Tests aus und baut die Gerätetests. Auf einem frischen Emulator ab Android 13 mit
`./gradlew :app:connectedDebugAndroidTest` ausführen. [Entwicklung und Abnahme](DEVELOPMENT.md)
beschreibt die gemeinsamen Testdaten, die Client-Erzeugung, das optionale Hersteller-SDK und Firebase.
**Demo ausprobieren** führt nach Bestätigung der Adresse zur Anmeldung im Browser. Die Demo sendet keine Push-Mitteilungen.

## Spezifikation

Das Verhalten beider Apps ist im Server-Repository festgelegt, nicht hier:

- Specs der Apps: `openspec/changes/add-mobile-apps/specs/mobile/app-*` in
  [entttom/metriowl](https://github.com/entttom/metriowl) (nach der Veröffentlichung: `openspec/specs/mobile/`)
- Vertrag des Servers: `openspec/specs/mobile/` (Geräte-Anmeldung, Geräte-Push, Push-Relay, Server-Kompatibilität) und
  die OpenAPI-Beschreibung der REST-API
- Gemeinsame Vertragsdateien (Operationsliste, Push-Testvektoren, Gestaltungsvorgaben): `docs/mobile/` im
  Server-Repository

## Regeln für dieses Repository

- **Keine Geheimnisse im Repository.** Signaturschlüssel, Store-Zugangsdaten, Relay-Schlüssel, API-Tokens und Adressen
  von Instanzen stehen nie in Code, Tests, Fixtures oder Protokollen. Geheimnisse der CI liegen nur in den Secrets von
  GitHub Actions.
- Commits nur mit der noreply-Adresse von GitHub.
- Jeden Text gibt es auf Deutsch und Englisch; jede Ansicht funktioniert in Hell, Dunkel und Automatisch.
- Die App protokolliert keine Inhalte, Tokens oder Adressen von Instanzen.

## Sicherheit

Die App entschlüsselt Mitteilungen nach RFC 8291 mit einem Geräteschlüssel. Schlägt das fehl, zeigt sie einen
neutralen Hinweis. Relay und Instanz sind eigene Dienste. Um die tatsächliche Zustellung zu prüfen, braucht es
FCM und eine Instanz außerhalb der Demo. Signaturschlüssel und Firebase-Konfiguration gehören nicht ins Repository.

## Lizenz

[Elastic License 2.0](LICENSE). Der Name „MetriOwl“ und das Eulen-Logo sind nicht Teil der Lizenz.
