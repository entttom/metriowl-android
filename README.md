# MetriOwl for Android

An Android companion for [MetriOwl](https://metriowl.com) teams. See today’s tasks and numbers, search apps,
answer reviews and support conversations, and approve drafts. Administration stays in the web app.

Built in Kotlin and Jetpack Compose for phones, tablets and foldables running Android 13 (API 33) or later.
The app checks `GET /api/v1/meta` for API level 1 or higher and `device-sign-in` before opening the browser.
Your permissions and the capabilities advertised by your instance determine which actions are available.

**Status:** development build, not a Play Store release. The default build needs no credentials to compile.
Live sign-in requires a compatible instance. Push delivery and in-app manufacturer feedback require separate setup.

[Deutsch](README.de.md)

## Build and check

Use JDK 21, Android SDK 36 and Build Tools 36.0.0. No credentials are needed:

```sh
python3 contract/check.py
./gradlew --no-daemon :app:assembleDebug testDebugUnitTest :app:assembleDebugAndroidTest :app:lintDebug
```

This runs local JVM and Robolectric tests and builds the device tests. Run those on a fresh Android 13+ emulator with
`./gradlew :app:connectedDebugAndroidTest`. See [development and release checks](DEVELOPMENT.md)
for server fixtures, client regeneration, optional manufacturer SDK and Firebase resources.
**Try the demo** opens browser sign-in after address confirmation. The demo sends no push notifications.

## Specifications

The behaviour of both apps is specified in the server repository, not here:

- App specs: `openspec/changes/add-mobile-apps/specs/mobile/app-*` in
  [entttom/metriowl](https://github.com/entttom/metriowl) (after release: `openspec/specs/mobile/`)
- Server contract: `openspec/specs/mobile/` (device sign-in, device push, push relay, server compatibility) and the
  OpenAPI description of the REST API
- Shared contract files (operation list, push test vectors, design tokens): `docs/mobile/` in the server repository

## Rules for this repository

- **No secrets in the repository.** Signing keys, store credentials, relay keys, API tokens and instance addresses
  never go into code, tests, fixtures or logs. CI secrets live only in GitHub Actions secrets.
- Commits use the GitHub noreply address only.
- Every text exists in English and German; every screen works in light, dark and automatic mode.
- The app never logs content, tokens or the address of an instance.

## Security

The Android client implements RFC 8291 decryption with a device key and falls back to a neutral notification
if decryption fails. The relay and instance are separate services; validating a deployment requires an FCM-enabled
build and a non-demo instance. Never commit signing keys or Firebase configuration.

## License

[Elastic License 2.0](LICENSE). The name "MetriOwl" and the owl logo are not part of the license.
