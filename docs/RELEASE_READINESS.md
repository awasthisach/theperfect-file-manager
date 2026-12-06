# Release Readiness Gates — The Perfect (`com.theperfectfilemanager`)

> Rule: Gates verified only inside the AI Studio sandbox are marked `SANDBOX-PASS` (pending GitHub Actions CI / owner hardware). Never mark a gate `PASS` without external CI or target-device evidence where required.

| Phase | Gate | Status | Evidence Path | Notes |
|---|---|---|---|---|
| P0 | 14-module skeleton builds (`compile_applet` / debug APK) | SANDBOX-PASS | `docs/PHASE_0_EVIDENCE.md` | Sandbox build only; pending GitHub CI |
| P0 | Android Lint (`lintDebug`) passes across all 14 modules | SANDBOX-PASS | `docs/PHASE_0_EVIDENCE.md` | Sandbox lint only; pending GitHub CI |
| P0 | Static checks (manifest `allowBackup=false`, zero permissions, pinned catalog, zero Hilt) | SANDBOX-PASS (Static Check) | `docs/PHASE_0_EVIDENCE.md` | Static XML/TOML checks only (not runtime Android OS tests) |
| P0 | GitHub Actions CI workflow (`.github/workflows/ci.yml`) passes on remote push | NOT VERIFIED | *(Pending GitHub push)* | Requires owner push to GitHub |
| P1 | `minSdk 26`, `"The Perfect"`, `:app` `com.theperfectfilemanager`, libs `com.theperfect.*`, manual `AppGraph` | SANDBOX-PASS (Static Check & Build) | `docs/PHASE_1_EVIDENCE.md` | Previously used template `com.example` / provisional `com.theperfect.app`; migrated and verified in sandbox |
| P1 | Room `2.7.0` KSP schema export (`1.json`, `2.json`), `MIGRATION_1_2`, FK & WAL logic tests | SANDBOX-PASS (Unencrypted SQLite Logic) | `docs/PHASE_1_EVIDENCE.md` | Executed on `sqlite-bundled-jvm` (unencrypted SQLite); initial failure + fix recorded |
| P1 | SQLCipher (`net.zetetic:sqlcipher-android:4.6.1`) compile, lint, key-material tests & static factory check | SANDBOX-PASS (Compile & Static Check) | `docs/PHASE_1_EVIDENCE.md` | Does **not** prove runtime disk encryption |
| P1 | **SQLCipher AES-256 on-disk encryption & wrong-key rejection (`libsqlcipher.so`)** | **NOT VERIFIED** | `docs/PHASE_1_EVIDENCE.md` | Requires Android device/emulator (unavailable in sandbox) |
| P1 | Platform/Toolchain Verification (`OD-01`) | SANDBOX-PASS (with `OD-07` STOP) | `docs/PLATFORM_VERIFICATION.md` | Legal/license approval remains human `OD-07` PENDING/STOP gate |
| P2 | Auth-bound Keystore keys, passphrase KDF, AEAD blob cipher, persisted lockout & vault lifecycle (`OD-05`) | SANDBOX-PASS (Unit & Static Checks) | `docs/PHASE_2_EVIDENCE.md` | JVM unit/policy tests & `AppGraph` wiring only; real Android Keystore TEE/StrongBox, `BiometricPrompt`, SQLCipher disk encryption & GitHub CI remain `NOT VERIFIED` |
| P3 | File browser, staged import/export, SAF + MediaStore only (`OD-04`) | NOT VERIFIED | — | PLANNED |
| P4 | Write-barrier snapshot backup & staged integrity-checked restore + crash-injection tests | NOT VERIFIED | — | PLANNED (`OD-14`: scheduled cloud backup disabled) |
| P5 | On-device ML Kit OCR (Latin + Devanagari, honest readiness) & paged normalized search | NOT VERIFIED | — | PLANNED (`OD-12`: no AI/neural/full-OCR-body claims) |
| P6 | Google Drive only (`OD-09` provisional default: `drive.appdata`, pending written owner confirmation), token lifecycle/revocation, resumable upload with fakes | NOT VERIFIED | — | PLANNED (`OD-09` PENDING OWNER CONFIRMATION, `OD-13`) |
| P7 | Settings, exact `DATA_MAP.md` parity in-app Privacy Policy (email/URL/distribution `TBD`), accessibility | NOT VERIFIED | — | PLANNED |
| P8 | Human legal/license review (`OD-07` `TBD`, 28 binary-only Google SDK entries: `PENDING-HUMAN-LEGAL`) & Play declaration (`OD-11`/`OD-21` deferred while `OD-20` personal use only) | NOT VERIFIED | — | **STOP — `PENDING-HUMAN-LEGAL` before any sharing** |
| P8 | Signed release build, SBOM, exact-SHA ORT gate, physical-device journeys & real benchmarks (`OD-17`) | NOT VERIFIED | — | PLANNED (requires physical Android hardware + GitHub CI) |
| S0 | Owner decisions addendum (`OD-20`–`OD-22`, `S-1`–`S-5`) & `SEMANTIC_SEARCH_V2_PLAN.md` recorded | SANDBOX-PASS | `docs/PHASE_S_0_EVIDENCE.md` | `OD-12`/`OD-15` wording revision remains `PENDING OWNER REVISION` |
| S1 | File inventory & metadata index (Room v3 `MIGRATION_2_3`, internal+SD enumeration, skip rules, vault exclusion, no-network static test, no ML) | SANDBOX-PASS (Unit & Static Checks) | `docs/PHASE_S_1_EVIDENCE.md` | Sandbox JVM tests only; GitHub CI & real Android storage/SD checks `NOT VERIFIED` |
| S2 | On-device ML Kit OCR extraction (Latin + Devanagari, `OD-19`, Room v4 `MIGRATION_3_4`, bundled models, no network) | SANDBOX-PASS (Unit, Migration & Static Checks) | `docs/PHASE_S_2_EVIDENCE.md` | Real device ML Kit OCR output, SQLCipher disk encryption, ML Kit legal terms, & GitHub CI remain `NOT VERIFIED` |
| S3 | On-device embedding engine, Room v5 BLOB table (`MIGRATION_4_5`), brute-force cosine search & license-gated provider boundary (`S-3`) | SANDBOX-PASS (Engine & Fake-Provider Tests; Model Selection STOP) | `docs/PHASE_S_3_EVIDENCE.md`, `docs/S3_MODEL_LICENSE_REVIEW.md` | Engine, BLOB storage, vault exclusion & fake-provider tests pass in sandbox; **model binary/runtime, human `S-3` license sign-off, real device inference & GitHub CI remain `NOT VERIFIED` / `STOP`** |
| S4 | Search UI & honest readiness states (`OD-12` revision required before "semantic search" UI copy) | NOT VERIFIED | — | PLANNED |
| S5 | Incremental resume, thermal/battery pause, exclusions, crash-injection tests | NOT VERIFIED | — | PLANNED |
| S6 | Cloud search plugin (`S-4` `CloudIndexProvider` SPI) | NOT VERIFIED | — | Not planned in v1; separate approval required |
