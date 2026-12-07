# The Perfect

## Overview

**The Perfect** is a privacy-focused, offline Android file manager rebuild in Kotlin and Jetpack Compose, structured around an encrypted vault, on-device OCR, and on-device search.

- **Application package (`:app`):** `com.theperfectfilemanager` (`minSdk = 26`)
- **Library & feature modules:** `com.theperfect.*` (`core-model`, `core-data`, `core-security`, `core-storage`, `core-backup`, `core-search`, `core-ocr`, `core-drive`, `core-testing`, `feature-browser`, `feature-vault`, `feature-search`, `feature-settings`)
- **Dependency injection:** Manual composition root (`AppGraph`; no Hilt)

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

- **Unit tests:** Room schema/migration and query tests (on `sqlite-bundled-jvm`), vault session/lockout/passphrase/cipher logic tests, OCR render-scale/EXIF/queue tests, file inventory/indexing/resumable cursor tests, and Search ViewModel tests.
- **Static policy tests:** Manifest security (`allowBackup=false`, permissions), version catalog pinning and unused-alias checks, bundled ML Kit no-network checks, `VaultState.Unlocked` naming checks, template cleanup checks, CI workflow checks, and README checks.

## Status

This project is under active incremental development. Do **not** treat any feature as complete or security-verified until physical-device and release-readiness gates pass (see `docs/RELEASE_READINESS.md` and `docs/OWNER_DECISIONS.md`).

- **Pending on-device verification (`NOT VERIFIED` on physical Android hardware):**
  - Android Keystore (TEE/StrongBox) auth-bound key generation and unlock
  - `BiometricPrompt` authentication and lockout behavior
  - SQLCipher (`libsqlcipher.so`) on-disk encryption and wrong-key rejection
  - On-device ML Kit OCR extraction accuracy (Latin and Devanagari)
  - Physical SD card enumeration and Android storage permissions behavior
- **Not wired / planned:**
  - Semantic search is **not wired** in the app (`isIndexStoreWired` defaults to `false`, no on-device embedding model binary/runtime is bundled, and model license review `S-3` is pending).
  - File browser, backup/restore, Google Drive integration, settings/privacy policy UI, and signed release candidate gates are still planned or unverified.

---

License: TBD (owner decision pending)
