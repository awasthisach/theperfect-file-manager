# Platform & Toolchain Verification (OD-01) — The Perfect

- **Date Verified:** 2026-12-05
- **Scope:** Build toolchain, Kotlin/AGP/KSP/SDK compatibility, Phase 1 dependencies, and license inventory.

---

## 1. Clarification on "Trims Platform"

This repository is a clean-slate rebuild where `"Trims"` was used strictly as a temporary Phase 0 working app name (previously renamed to provisional `com.theperfect.app` and now finalized as **`The Perfect`** / `com.theperfectfilemanager` per `OD-03`). There is **no separate external "Trims" SDK, library, or proprietary framework** imported into this repository. The platform verified below is the Android build toolchain and dependencies in this workspace.

---

## 2. Verified Toolchain & SDK Support

| Component | Pinned Version | Status | Notes |
|---|---|---|---|
| Gradle | `9.3.1` | Verified | Configuration cache enabled; deterministic pinned setup in `.github/workflows/ci.yml` |
| JDK (Build Runtime) | `21.0.13.1` (Eclipse Temurin) | Verified | Java 11 bytecode target (`sourceCompatibility` / `targetCompatibility = 11`) |
| Android Gradle Plugin (AGP) | `9.1.1` | Verified | Built-in Kotlin support across all 14 modules |
| Kotlin | `2.4.21` | Verified | Pinned in `gradle/libs.versions.toml` |
| KSP (`com.google.devtools.ksp`) | `2.3.14` | Verified | Generates Room 2.7.0 Kotlin DAO/DB implementations and exports schema JSON |
| `compileSdk` / `targetSdk` | `36` (minor 1) / `36` | Verified | Consistent across `:app` and all 13 library modules |
| `minSdk` | `26` (Android 8.0) | Verified | Applied across all 14 modules per `OD-16` and enforced by `VersionCatalogPolicyTest` |

---

## 3. Phase 1 Dependency Compatibility & License Inventory

> **STOP Notice (`OD-07`):** The table below records upstream license declarations for informational engineering review only. **No license or binary SDK entry is approved by AI Studio.** A human legal reviewer must complete `OD-07` (including the 28 binary-only Google SDK entries once later phases add Play Services / ML Kit / Drive artifacts) before Phase 8 release.

| Dependency (Pinned) | Module | Purpose | Declared Upstream License | Legal Approval (`OD-07`) |
|---|---|---|---|---|
| `androidx.room:room-runtime:2.7.0` | `:core-data` | Local SQLite ORM runtime | Apache-2.0 | Pending human review (`OD-07`) |
| `androidx.room:room-ktx:2.7.0` | `:core-data` | Room Coroutines & Flow extensions | Apache-2.0 | Pending human review (`OD-07`) |
| `androidx.room:room-compiler:2.7.0` | `:core-data` (`ksp`) | Compile-time SQL verification & schema export | Apache-2.0 | Pending human review (`OD-07`) |
| `androidx.sqlite:sqlite:2.5.0` | `:core-data` | SupportSQLite abstraction required by Room + SQLCipher | Apache-2.0 | Pending human review (`OD-07`) |
| `androidx.sqlite:sqlite-bundled:2.5.0` | `:core-data` (`testImplementation` only) | Native SQLite driver for JVM migration/FK unit tests | Apache-2.0 (SQLite C core: Public Domain) | Pending human review (`OD-07`) |
| `net.zetetic:sqlcipher-android:4.6.1` | `:core-data` | AES-256 encrypted SQLite engine (`libsqlcipher.so`, 16 KB page aligned, API 23+) | BSD-style 3-clause (SQLCipher Community Edition) + OpenSSL/Apache-2.0 notice obligations | Pending human review (`OD-07`) |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2` | `:core-model`, `:core-data` | Coroutines & reactive `Flow` | Apache-2.0 | Pending human review (`OD-07`) |
| `org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2` | `:core-data` (`testImplementation`) | Deterministic coroutine testing | Apache-2.0 | Pending human review (`OD-07`) |
| AndroidX Core / Lifecycle / Compose UI / Material 3 | `:app` | App shell UI framework | Apache-2.0 | Pending human review (`OD-07`) |

---

## 4. Platform Blockers & Sandbox Limitations

1. **No Phase 1 Build Blocker:** All 14 modules compile cleanly with `minSdk = 26`, AGP `9.1.1`, Kotlin `2.4.21`, KSP `2.3.14`, Room `2.7.0`, and `net.zetetic:sqlcipher-android:4.6.1`.
2. **Repository `LICENSE` File Missing (`OD-07` STOP):** No repository `LICENSE` file has been created because repository license selection requires human owner/legal approval (`OD-07`).
3. **Native `libsqlcipher.so` Runtime Execution:** `sqlcipher-android` ships Android Bionic `.so` libraries, which cannot be loaded on a Linux glibc JVM without an Android device/emulator. Therefore:
   - Schema export (`1.json`, `2.json`), `MIGRATION_1_2`, `PRAGMA foreign_keys = ON`, `PRAGMA foreign_key_check`, `PRAGMA integrity_check`, and WAL checkpointing are verified on real native SQLite via `BundledSQLiteDriver` on JVM.
   - Real on-device `libsqlcipher.so` AES-256 encryption/wrong-key rejection remains **`NOT VERIFIED`** until run on Android hardware/emulator (Phase 8 / GitHub instrumentation).
