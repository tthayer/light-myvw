# VW Remote for Light Phone III

An intentional, no-feed Volkswagen companion built on the
[Light Phone III SDK](https://github.com/lightphone/light-sdk). It mirrors the
useful parts of the US **myVW** app:

- lock and unlock doors
- start and stop EV charging
- start and stop cabin climate control
- flash the lights or honk the horn
- battery / fuel, estimated range, charging state, climate, door and window
  state, odometer, and last-parked coordinates
- multiple vehicles per account

No analytics, ads, feeds, or background tracking.

## Status

| Area | State |
| --- | --- |
| Light SDK tool scaffold | Builds against `light-sdk` 0.2.12 |
| UI, navigation, demo mode | Working |
| myVW sign-in protocol | Implemented |
| Live myVW sign-in | **Often blocked by Volkswagen** |
| Status + remote commands | Implemented, untested on live cars |

**Read this before trying your account.** Volkswagen tightened its North
American token endpoint around July 2026. The password step still succeeds, but
the authorization-code exchange can return:

```json
{"error":{"errorCode":"INVALID_REQUEST",
"origin":"CarnetSPAuthorizationServer"}}
```

with HTTP 401. VW now appears to require its official, Play-Integrity-attested
app for that exchange. The Light Phone has no Play Services, so an on-device
third-party client cannot satisfy it. This is a server-side gate, not a bad
password. The app reports it as `AuthBlocked` and explains it in the UI instead
of asking you to retry the password.

If VW relaxes that gate, or your account is not affected, the client should
work. Until then use **DEMO** in the app to exercise the full UI. See
[`docs/AUTH.md`](docs/AUTH.md) for the protocol notes and the evidence.

## Build

Requirements:

- JDK 21 for Gradle, JDK 17 for the SDK's Java toolchain
- Android SDK platform 36 and build-tools 36.0.0
- `local.properties` with `sdk.dir=...`

```bash
export JAVA_HOME=/path/to/jdk-21
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew -DlightSdk.toolOnly=true :tool:assembleDebug
```

The SDK's `:plugin` module asks Gradle for a Java 17 toolchain. If Gradle cannot
find your JDKs, list them in `~/.gradle/gradle.properties`:

```properties
org.gradle.java.installations.paths=/path/to/jdk-17,/path/to/jdk-21
```

Output: `tool/build/outputs/apk/debug/tool-debug.apk`.

The upstream SDK's build plugin restricts dependencies to its allowlist; this
tool uses only the SDK UI/client modules, Ktor, OkHttp, coroutines,
serialization, and DataStore, all already allowed.

### Install

Follow the Light SDK's [local install guide](docs/sideloading/README.md). In
short: enable developer mode on the Light dashboard, open Tool Manager on the
phone, upload the SDK development key fingerprint, then upload the APK. Or use
the SDK's `uploadTool` Gradle task.

## Architecture

```
tool/src/main/kotlin/com/tony/lightvw/
├── data/
│   ├── VwModels.kt       # persisted session, garage, snapshot, commands
│   ├── SecureStore.kt    # AES-GCM encryption via Android Keystore + DataStore
│   ├── VwApi.kt          # myVW OIDC sign-in, garage, status, commands
│   └── VwRepository.kt   # session lifecycle, token refresh, demo data
└── ui/
    ├── HomeScreen.kt             # Light SDK screens (setup, car, controls...)
    └── HomeScreenViewModel.kt    # state and actions
```

The data layer is deliberately isolated. If VW's gate changes, or a user runs a
compatible relay/aggregator, only `VwApi` needs replacing.

### Privacy and secrets

- Email, password, S-PIN, and tokens are stored in the tool's private DataStore.
- The payload is encrypted with a non-exportable AES-GCM key in the Android
  Keystore.
- The password is retained so a full re-login can recover an expired refresh
  token. It never leaves the phone except in the HTTPS request to
  `identity.na.vwgroup.io`.
- No crash reporting, analytics, or third-party servers.

## Scope and limitations

Implemented: the remote-control and status surface listed above.

Not implemented: service scheduling, dealer search, service history, DriveView
scores, alerts/geofences, trip statistics, and subscription management. Those
need additional VW endpoints (or are account/business features) and were left
out rather than faked.

Known risks:

- The API is unofficial. VW can change or block it at any time.
- Remote commands can be rate-limited per account. The app does not poll in the
  background or spam the API.
- The MPS command paths are the older Car-Net paths; newer vehicles may only
  accept different routes. Errors are surfaced verbatim.
- Do not use this for safety-critical decisions. The car's own indicators and
  locks always win.

## Legal

Not affiliated with or endorsed by Volkswagen AG or Volkswagen Group of America.
"Volkswagen", "VW", "myVW", and "Car-Net" are trademarks of their owners. Using
an unofficial client may violate the myVW terms of service. Use your own
account at your own risk.

## License

MIT. This repository is derived from the Light SDK scaffolding, also MIT,
copyright The Light Phone. See [`LICENSE`](LICENSE).
