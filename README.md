# MetriOwl for Android

The companion app for teams that use [MetriOwl](https://metriowl.com): answer reviews and support conversations,
approve drafts, see today's numbers and get end-to-end encrypted notifications. Administration stays in the web app.

Kotlin, Jetpack Compose, Android 13 (API 33) or later, phones, tablets and foldables. Works with any MetriOwl instance from API level 1 (`GET /api/v1/meta`).

**Status:** in development (stage 2 of the mobile plan). Not yet in the store.

[Deutsch](README.de.md)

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

Notifications are encrypted on the MetriOwl instance for this device (RFC 8291) and pass the push relay
(`push.metriowl.com`) and Apple/Google only in encrypted form. You can verify that in this code and build the app
with your own relay.

## License

[Elastic License 2.0](LICENSE). The name "MetriOwl" and the owl logo are not part of the license.
