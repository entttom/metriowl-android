# MetriOwl für Android

Die Begleit-App für Teams, die [MetriOwl](https://metriowl.com) nutzen: Reviews und Support-Konversationen
beantworten, Entwürfe freigeben, die Zahlen des Tages sehen und Ende-zu-Ende verschlüsselte Mitteilungen erhalten. Die
Verwaltung bleibt in der Weboberfläche.

Kotlin, Jetpack Compose, Android ab 13 (API 33), Telefone, Tablets und Faltgeräte. Arbeitet mit jeder MetriOwl-Instanz ab API-Stand 1 (`GET /api/v1/meta`).

**Stand:** in Entwicklung (Stufe 2 des Mobil-Plans). Noch nicht im Store.

[English](README.md)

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

Mitteilungen werden auf der MetriOwl-Instanz für dieses Gerät verschlüsselt (RFC 8291) und passieren das Push-Relay
(`push.metriowl.com`) sowie Apple und Google nur verschlüsselt. Das lässt sich in diesem Code nachprüfen, und die App
lässt sich mit eigenem Relay selbst bauen.

## Lizenz

[Elastic License 2.0](LICENSE). Der Name „MetriOwl“ und das Eulen-Logo sind nicht Teil der Lizenz.
