# Android engineering and release checks

The server owns the mobile OpenSpec change. A successful build establishes neither account access nor store readiness.
No signing material, service credentials, workspace addresses or real review content belong in this repository.

## Reproduce

Use JDK 21, the checked-in Gradle 8.13 wrapper, Android SDK Platform 36 and Build Tools 36.0.0. The debug build
requires no Google, vendor, relay or store account.

```sh
python3 contract/check.py
./gradlew --no-daemon :app:assembleDebug testDebugUnitTest :app:assembleDebugAndroidTest :app:lintDebug
# A fresh API 33+ test device or emulator (do not use a populated personal device):
./gradlew :app:connectedDebugAndroidTest
```

The first Gradle command runs JVM tests including the exported launcher and Compose scenarios on Robolectric.
It **builds** the instrumented tests; only the second Gradle command runs them on Android. The APK is in
`app/build/outputs/apk/debug/`. The test APK is in `app/build/outputs/apk/androidTest/debug/`.
A generic debug app can still sign into an eligible HTTPS instance via browser-based PKCE.
Do not install an unsigned review build over production.

## Looking at every screen without a device

`ScreenshotTest` draws the real screens with the recorded mock answers on the computer: a phone in light and dark, a
tablet, and a phone in English with the largest text. It is skipped unless both variables are set.

```sh
METRIOWL_SCREENSHOT_FIXTURES="$IOS_REPO/UITests/Fixtures:$IOS_REPO/Contract/mock" METRIOWL_SCREENSHOTS=/tmp/metriowl-shots \
  ./gradlew :app:testDebugUnitTest --tests "*ScreenshotTest*"
```

The test only fails when a screen crashes; the pictures are there to be looked at after every change to the layout.

## Release bundle for Google Play

Play App Signing holds the app signing key; this build signs only with the upload key. Two gitignored files in the
project folder hold everything secret:

* `keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword` for the upload key (keep the
  `.jks` itself outside the repository, e.g. `keytool -genkeypair -v -keystore ~/keys/metriowl-upload.jks -alias upload
  -keyalg RSA -keysize 4096 -validity 10000`).
* `play-publisher-credentials.json`, the key of a Play Console service account with release rights for
  `com.metriowl.app` (or `-PplayPublisherCredentials=…` for another path).

`versionCode` follows the build time (`yyMMddHH * 60 + minute`), so every build can be uploaded without editing it.

```sh
./gradlew :app:bundleRelease              # signed app/build/outputs/bundle/release/app-release.aab
./gradlew :app:publishReleaseBundle       # build and upload to the internal test track (Gradle Play Publisher)
./gradlew :app:promoteReleaseArtifact --from-track internal --promote-track production
```

Without `keystore.properties` the bundle is unsigned and Play rejects it. As long as the app has never been published,
Play accepts only draft releases: add `--release-status draft` and roll the release out in the Play Console.

## Shared contract

Use the server checkout that corresponds to this branch. Refresh `contract/operations.txt` from
`docs/mobile/operations.txt` and `core/src/test/resources/push-vectors.json` from `docs/mobile/push-vectors.json`
together. The latter is a **public, synthetic** test key and ciphertext vectors, packaged only in tests.

```sh
# Use a downloaded OpenAPI description from the corresponding server release; never include instance URLs.
python3 contract/generate.py /path/to/openapi.json --check
# To intentionally regenerate, remove --check and inspect the resulting diff.

# Verify operation list, push vectors and generated paths/fields against a matching server checkout:
MOBILE=/path/to/metriowl/docs/mobile
python3 contract/check.py --mobile "$MOBILE" --openapi /path/to/openapi.json
METRIOWL_FIXTURES="$MOBILE/mock/recorded" ./gradlew --no-daemon :core:testDebugUnitTest
```

The opt-in fixtures are read from disk and replayed over loopback instead of the built-in synthetic responses.
No cleartext exception is present in the app. The local suite also uses MockWebServer to exercise concurrent token refresh, 401 and offline logout, permission withdrawal, ETags,
idempotency, rate limits, timeouts, origin validation and PKCE. It runs without a server checkout.

## Configuration boundaries

* The OAuth client is `metriowl-android` with redirect `com.metriowl.app:/oauth/callback`. The HTTPS
  `/connect` app link additionally requires the server's Digital Asset Links entry for the **actual**
  signing certificate. A debug install cannot prove production QR linking.
* The app does not ship a Firebase project. For a private push build, provision the project for
  `com.metriowl.app` and inject the Firebase Android resources into the ignored
  `app/src/main/res/values/firebase_local.xml` at build time (including `google_app_id`,
  `google_api_key`, `project_id` and `gcm_defaultSenderId`). Never add a service account, private relay key,
  signing keystore or FCM HTTP server credentials. Disable analytics collection and auto-registration by default.
  Relay addressing requires a non-demo workspace that supports device push.
* The optional manufacturer profile uses the headless `metriowl-kotlin` 0.3.0 SDK. Set Gradle properties
  `vendor=true`, `vendorOrigin` (manufacturer HTTPS origin only) and `vendorPublicKey` (public SDK app key)
  outside the repository: as `-P` options or in the gitignored `vendor.properties` in the project folder, which
  release builds read. Never substitute the workspace origin or a device credential. The only analytics
  event emitted by app code is `app_opened` without properties; the account screen has an off switch.
  The SDK supplies its own installation/session metadata. Feedback goes directly to the manufacturer;
  attaching diagnostics requires separate consent, off by default. Without this profile the default
  build performs no manufacturer SDK calls and links to the product website for help.
* Account and push material live in no-backup, Keystore-encrypted storage. Activities, services, callbacks and
  workers share the default process and the same refresh mutex. Do not assign a separate Android process.
  On offline logout only a minimal encrypted revocation ticket remains until WorkManager reaches the server.
  Widget amounts require financial permission. By default they are rendered only for a recognized, unlocked
  home screen; unknown and lock-screen hosts fail closed. Explicit opt-in permits locked display. Launchers
  control badge rendering and may retain their last RemoteViews until the next update.

## Reading reports and handling unavailable actions

* All-app ratings and usage load in groups of eight. Inspect the reported coverage and load more before treating
  a partial batch as the whole workspace. Usage compares two intervals. Error and version details use the app
  drill-down. Alert trends refer to loaded, unresolved detections.
* Monetary aggregates use reported dashboard currency. No client-side currency conversion or cross-currency
  addition is performed. When permissions change the app drops cached responses and rechecks the widget settings.
* A server may not expose an approval draft identifier in a push. Approval is offered only after resolving
  the current draft and its version; otherwise open the review. Unavailable server actions are not simulated.

## Acceptance still requiring devices, test accounts or external services

| OpenSpec | Run before release |
| --- | --- |
| 12–14 | Check both languages, light/dark, large text, back preview, cold and direct launch, reduced motion and accessibility. Exercise custom tabs, QR links, lock grace, revoked access, offline restart, role and permission changes. |
| 15–17 | Use an isolated workspace with Admin, Editor and Viewer. Verify ownership, undo, conflicting edits, AI/gate warnings and blocks, approval routing, attachments, paging, read state, finance redaction and TalkBack chart values. |
| 18 | Use an FCM-enabled test build, not the public demo. Verify the one-action prompt, denied permission, receipt while idle, token rotation, lock-screen actions and unread count. |
| 19 | Compare widget sizes and per-app scope, remove the last widget and check signal subscriptions; run a 24-hour test. Exercise fold/unfold, multi-window, keyboard, accessibility and manufacturer feedback with analytics disabled. |
| 20–21 | Capture actual screenshots, review privacy disclosures, verify the store listing and distribution signature, run internal and open testing, then compare with iOS. Never infer these results from a JVM or CI run. |

No app-store submission, release signing, production push delivery, device acceptance or screenshot approval is part of the build.
