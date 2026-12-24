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

> **STOP Notice (`OD-07` — `PENDING-HUMAN-LEGAL`):** The table below records upstream license declarations for informational engineering review only. **No license or binary SDK entry is approved by AI Studio.** A human legal reviewer must complete `OD-07`, and the **28 binary-only Google SDK entries** remain strictly **`PENDING-HUMAN-LEGAL`**.

| Dependency (Pinned) | Module | Purpose | Declared Upstream License | Legal Approval (`OD-07`) |
|---|---|---|---|---|
| `androidx.room:room-runtime:2.7.0` | `:core-data` | Local SQLite ORM runtime | Apache-2.0 | `PENDING-HUMAN-LEGAL` (`OD-07`) |
| `androidx.room:room-ktx:2.7.0` | `:core-data` | Room Coroutines & Flow extensions | Apache-2.0 | `PENDING-HUMAN-LEGAL` (`OD-07`) |
| `androidx.room:room-compiler:2.7.0` | `:core-data` (`ksp`) | Compile-time SQL verification & schema export | Apache-2.0 | `PENDING-HUMAN-LEGAL` (`OD-07`) |
| `androidx.sqlite:sqlite:2.5.0` | `:core-data` | SupportSQLite abstraction required by Room + SQLCipher | Apache-2.0 | `PENDING-HUMAN-LEGAL` (`OD-07`) |
| `androidx.sqlite:sqlite-bundled-jvm:2.5.0` | `:core-data` (`testImplementation` only) | Native SQLite driver for JVM migration/FK unit tests | Apache-2.0 (SQLite C core: Public Domain) | `PENDING-HUMAN-LEGAL` (`OD-07`) |
| `net.zetetic:sqlcipher-android:4.6.1` | `:core-data` | AES-256 encrypted SQLite engine (`libsqlcipher.so`, 16 KB page aligned, API 23+) | BSD-style 3-clause (SQLCipher Community Edition) + OpenSSL/Apache-2.0 notice obligations | `PENDING-HUMAN-LEGAL` (`OD-07`) |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2` | `:core-model`, `:core-data`, `:core-search`, `:core-ocr` | Coroutines & reactive `Flow` | Apache-2.0 | `PENDING-HUMAN-LEGAL` (`OD-07`) |
| `org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2` | `:core-data`, `:core-search`, `:core-ocr` (`testImplementation`) | Deterministic coroutine testing | Apache-2.0 | `PENDING-HUMAN-LEGAL` (`OD-07`) |
| `com.google.mlkit:text-recognition:16.0.1` | `:core-ocr` | Bundled on-device ML Kit Text Recognition v2 (Latin, `OD-19`, no runtime model download) | Google ML Kit Terms of Service / Google APIs Terms of Service (proprietary binary AAR + bundled native model) | **`NOT VERIFIED` (`PENDING-HUMAN-LEGAL` / `OD-07`)** |
| `com.google.mlkit:text-recognition-devanagari:16.0.1` | `:core-ocr` | Bundled on-device ML Kit Text Recognition v2 (Devanagari, `OD-19`, no runtime model download) | Google ML Kit Terms of Service / Google APIs Terms of Service (proprietary binary AAR + bundled native model) | **`NOT VERIFIED` (`PENDING-HUMAN-LEGAL` / `OD-07`)** |
| `androidx.test:runner:1.6.2` | `:core-ocr` (`androidTestImplementation` only) | Device-only AndroidJUnitRunner & InstrumentationRegistry for real hardware ML Kit OCR test (no Espresso) | Apache-2.0 | `PENDING-HUMAN-LEGAL` (`OD-07`) |
| AndroidX Core / Lifecycle / Compose UI / Material 3 | `:app` | App shell UI framework | Apache-2.0 | `PENDING-HUMAN-LEGAL` (`OD-07`) |
| 28 binary-only Google SDK entries (Play Services / ML Kit / Drive binary artifacts) | `:core-ocr` (ML Kit S2) & future phases | Bundled ML Kit S2 + planned optional SDKs | Proprietary / Google Android SDK & ML Kit binary terms | **`NOT VERIFIED` / `PENDING-HUMAN-LEGAL`** |

> **Phase S2 ML Kit Manifest & Offline Note:** Both `com.google.mlkit:text-recognition:16.0.1` and `com.google.mlkit:text-recognition-devanagari:16.0.1` bundle their models inside the APK (no runtime Play Services model download). Because ML Kit transitively pulls `com.google.android.datatransport:transport-backend-cct` (which declares `INTERNET` and `ACCESS_NETWORK_STATE` in its AAR manifest), `core-ocr/src/main/AndroidManifest.xml` explicitly removes both permissions via `tools:node="remove"`, keeping the merged APK free of network permissions in Phase S2. Legal terms for ML Kit remain **`NOT VERIFIED`** until human legal review (`OD-07`).

---

## 4. Platform Blockers & Sandbox Limitations

1. **No Phase 1 Build Blocker:** All 14 modules compile cleanly with `minSdk = 26`, AGP `9.1.1`, Kotlin `2.4.21`, KSP `2.3.14`, Room `2.7.0`, and `net.zetetic:sqlcipher-android:4.6.1`.
2. **Repository `LICENSE` File Missing (`OD-07` STOP):** No repository `LICENSE` file has been created because repository license selection requires human owner/legal approval (`OD-07`).
3. **Native `libsqlcipher.so` Runtime Execution:** `sqlcipher-android` ships Android Bionic `.so` libraries, which cannot be loaded on a Linux glibc JVM without an Android device/emulator. Therefore:
   - Schema export (`1.json`, `2.json`), `MIGRATION_1_2`, `PRAGMA foreign_keys = ON`, `PRAGMA foreign_key_check`, `PRAGMA integrity_check`, and WAL checkpointing are verified on real native SQLite via `BundledSQLiteDriver` on JVM.
   - Real on-device `libsqlcipher.so` AES-256 encryption/wrong-key rejection remains **`NOT VERIFIED`** until run on Android hardware/emulator (Phase 8 / GitHub instrumentation).

> **Update Addendum (2026-12-24):** The historical Phase 1 verification above was recorded on `2026-12-05` with `net.zetetic:sqlcipher-android:4.6.1` (`docs/PHASE_1_EVIDENCE.md`). On `2026-12-19` (`e448475`), `gradle/libs.versions.toml` was updated to `net.zetetic:sqlcipher-android:4.22.0`. Compile/lint/unit/APK/emulator-smoke/SBOM verification for `4.22.0` passed on `main` commit `95873cd` (Android CI run `51687134533`). On-device SQLCipher runtime encryption and wrong-key rejection remain **`NOT VERIFIED`**.
