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
| P2 | Auth-bound Keystore keys, passphrase option, lockout & vault lifecycle (`OD-05`) | NOT VERIFIED | — | BLOCKED until written owner confirmation of `OD-05` & `OD-09`, green GitHub CI run, and fresh Phase 1 evidence |
| P3 | File browser, staged import/export, SAF + MediaStore only (`OD-04`) | NOT VERIFIED | — | PLANNED |
| P4 | Write-barrier snapshot backup & staged integrity-checked restore + crash-injection tests | NOT VERIFIED | — | PLANNED (`OD-14`: scheduled cloud backup disabled) |
| P5 | On-device ML Kit OCR (Latin + Devanagari, honest readiness) & paged normalized search | NOT VERIFIED | — | PLANNED (`OD-12`: no AI/neural/full-OCR-body claims) |
| P6 | Google Drive only (`OD-09` provisional default: `drive.appdata`, pending written owner confirmation), token lifecycle/revocation, resumable upload with fakes | NOT VERIFIED | — | PLANNED (`OD-09` PENDING OWNER CONFIRMATION, `OD-13`) |
| P7 | Settings, exact `DATA_MAP.md` parity in-app Privacy Policy (email/URL/distribution `TBD`), accessibility | NOT VERIFIED | — | PLANNED |
| P8 | Human legal/license review (`OD-07` `TBD`, 28 binary-only Google SDK entries: `PENDING-HUMAN-LEGAL`) & Play declaration (`OD-11` `TBD`) | NOT VERIFIED | — | **STOP — `PENDING-HUMAN-LEGAL` / HUMAN OWNER REQUIRED** |
| P8 | Signed release build, SBOM, exact-SHA ORT gate, physical-device journeys & real benchmarks (`OD-17`) | NOT VERIFIED | — | PLANNED (requires physical Android hardware + GitHub CI) |
