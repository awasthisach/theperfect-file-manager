# The Perfect

## Overview

**The Perfect** is a privacy-focused, offline Android file manager rebuild in Kotlin and Jetpack Compose, structured around an encrypted vault, on-device OCR, and on-device search.

- **Application package (`:app`):** `com.theperfectfilemanager` (`minSdk = 26`)
- **Library & feature modules:** `com.theperfect.*` (`core-model`, `core-data`, `core-security`, `core-storage`, `core-backup`, `core-search`, `core-ocr`, `core-drive`, `core-testing`, `feature-browser`, `feature-vault`, `feature-search`, `feature-settings`)
- **Dependency injection:** Manual composition root (`AppGraph`; no Hilt)

## Product Policy

- **Free:** the app has no price and no in-app purchases.
- **No ads:** the app shows no advertising and contains no ad SDK (checked in the repository audit).
- **Offline by design:** the app makes no network calls in this version.
- **Backups are local only:** vault backups are saved and restored through the system file picker on the device. Nothing is uploaded automatically.
- **Google Drive is not in v1.** `core-drive` is a skeleton and is not wired into the app.
- **All-Files Access (`MANAGE_EXTERNAL_STORAGE`):** optional and declinable; declared for the personal-use build and used on Android 11+ when granted (falls back to SAF folder selection when declined, with volume-wide direct search indexing unavailable for ungranted folders). See `docs/PERMISSIONS.md`.

## Build

**Prerequisites:**
- **JDK 21**
- **Android SDK** (configured via `ANDROID_SDK_ROOT` / `ANDROID_HOME`)

**Gradle commands:**
```bash
./gradlew testDebugUnitTest
./gradlew lintDebug
./gradlew :app:assembleDebug
```

## Tests

The repository currently includes **JVM unit tests** and **static policy tests** located under `<module>/src/test/java/` across all 14 Gradle modules:

- **Unit tests:** Room schema/migration and query tests (on `sqlite-bundled-jvm`), vault session/lockout/passphrase/cipher logic tests, vault backup archive/verifier/restore-service tests, OCR render-scale/EXIF/queue tests, file inventory/indexing/resumable cursor tests, and Search ViewModel tests.
- **Static policy tests:** Manifest security (`allowBackup=false`, permissions), version catalog pinning and unused-alias checks, bundled ML Kit no-network checks, `VaultState.Unlocked` naming checks, template cleanup checks, CI workflow checks, and README checks.

## Status

This project is under active incremental development. Do **not** treat any feature as complete or security-verified until physical-device and release-readiness gates pass (see `docs/RELEASE_READINESS.md` and `docs/OWNER_DECISIONS.md`).

- **Implemented in code (merged to `main`), pending on-device verification (`NOT VERIFIED` on physical Android hardware):**
  - Android Keystore (TEE/StrongBox) auth-bound key generation and unlock
  - `BiometricPrompt` authentication and lockout behavior
  - SQLCipher (`libsqlcipher.so`) on-disk encryption and wrong-key rejection
  - Local encrypted vault backup (create) and restore (passphrase required; biometric unlock must be enabled again after a restore)
  - On-device ML Kit OCR extraction accuracy (Latin and Devanagari)
  - Physical SD card enumeration and Android storage permissions behavior
- **Not wired / planned:**
  - Semantic search is **not wired** in the app (`isIndexStoreWired` defaults to `false`, no on-device embedding model binary/runtime is bundled, and model license review `S-3` is pending).
  - Google Drive integration is **not in v1** (scheduled cloud backup is disabled per `OD-14`).
  - Settings/privacy policy UI completion and signed release candidate gates are still planned or unverified.
  - CI `debug-apk` artifacts are signed with an **ephemeral debug keystore** for internal testing only and are **not** a production signing identity.
- **Owner actions pending (not decided in code):**
  - Privacy policy legal text (`OD-22`).
  - Google Play Console declaration for `MANAGE_EXTERNAL_STORAGE` (`OD-21` / `OD-11`).

---

License: TBD (owner decision pending)
