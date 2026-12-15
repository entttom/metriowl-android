# MetriOwl für Android

**Stand: Repository-Grundgerüst.** Der Standardbranch enthält nur Dokumentation und Projektregeln.
Es gibt hier keinen Android-Quellcode, kein Gradle-Projekt, kein APK und keine ausführbaren Tests oder CI-Workflows.

Die geplante Begleit-App für [MetriOwl](https://metriowl.com) soll Reviews, Entwurfsfreigaben,
Support-Konversationen, Kennzahlen und Mitteilungen auf Android bringen. Die Verwaltung soll in der
Weboberfläche bleiben. Kotlin, Jetpack Compose, Android ab 13 (API 33) sowie die Unterstützung für Telefone,
Tablets und Faltgeräte sind Ziele, keine geprüfte Kompatibilität. Ob eine Instanz unterstützt wird, hängt neben dem
API-Stand auch von den [Mobilfunktionen der Instanz](https://github.com/entttom/metriowl/blob/main/openspec/specs/mobile/server-compatibility/spec.md) ab.

[English](README.md)

## Spezifikation

- [Geplantes Verhalten der mobilen Apps](https://github.com/entttom/metriowl/tree/main/openspec/changes/add-mobile-apps/specs/mobile)
- [Mobilfunktionen des Servers](https://github.com/entttom/metriowl/blob/main/docs/MOBILE.md) und
  [REST-API](https://github.com/entttom/metriowl/blob/main/docs/API.md)
- [Gemeinsame Operationsliste, Push-Testvektoren und Gestaltungsvorgaben](https://github.com/entttom/metriowl/tree/main/docs/mobile)

## Regeln für dieses Repository

- **Keine Geheimnisse im Repository.** Signaturschlüssel, Store-Zugangsdaten, Relay-Schlüssel, API-Tokens und Adressen
  von Instanzen stehen nie in Code, Tests, Fixtures oder Protokollen. Geheimnisse der CI liegen nur in den Secrets von
  GitHub Actions.
- Commits nur mit der noreply-Adresse von GitHub.
- App-Texte auf Deutsch und Englisch anbieten; helles, dunkles und systemgesteuertes Design unterstützen.
- Arbeitsinhalte, Tokens und Adressen von Instanzen nicht protokollieren.

## Sicherheit

Die [Mobil-Spezifikation des Servers](https://github.com/entttom/metriowl/blob/main/docs/MOBILE.md) sieht
eine gerätebezogene Verschlüsselung nach RFC 8291 vor, bevor Mitteilungen über das Relay an Firebase Cloud
Messaging weitergeleitet werden. Auf diesem Branch gibt es dazu keine Android-Implementierung, die man bauen
oder prüfen könnte.

## Lizenz

[Elastic License 2.0](LICENSE). Der Name „MetriOwl“ und das Eulen-Logo sind nicht Teil der Lizenz.
