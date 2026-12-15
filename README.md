# MetriOwl for Android

**Status: repository scaffold.** The default branch contains documentation and repository rules only.
It has no Android app source, Gradle project, APK, tests or CI workflow to run.

The planned companion app for [MetriOwl](https://metriowl.com) will bring reviews, draft approvals,
support conversations, key metrics and notifications to Android. Administration is intended to stay
in the web app. Kotlin, Jetpack Compose, Android 13 (API 33) or later, and support for phones, tablets
and foldables are design targets, not verified compatibility. Instance compatibility also depends on the
[server's mobile capabilities](https://github.com/entttom/metriowl/blob/main/openspec/specs/mobile/server-compatibility/spec.md),
not just the API level.

[Deutsch](README.de.md)

## Specifications

- [Planned mobile app behavior](https://github.com/entttom/metriowl/tree/main/openspec/changes/add-mobile-apps/specs/mobile)
- [Server-side mobile behavior](https://github.com/entttom/metriowl/blob/main/docs/MOBILE.md) and
  [REST API](https://github.com/entttom/metriowl/blob/main/docs/API.md)
- [Shared API operations, push test vectors and design tokens](https://github.com/entttom/metriowl/tree/main/docs/mobile)

## Rules for this repository

- **No secrets in the repository.** Signing keys, store credentials, relay keys, API tokens and instance addresses
  never go into code, tests, fixtures or logs. CI secrets live only in GitHub Actions secrets.
- Commits use the GitHub noreply address only.
- Provide all app text in English and German and support light, dark and system theme settings.
- Do not log workspace content, tokens or instance addresses.

## Security

The [server's mobile design](https://github.com/entttom/metriowl/blob/main/docs/MOBILE.md) calls for
RFC 8291 device encryption before notifications pass through the relay to Firebase Cloud Messaging.
There is no Android implementation on this branch to build or verify against that design.

## License

[Elastic License 2.0](LICENSE). The name "MetriOwl" and the owl logo are not part of the license.
