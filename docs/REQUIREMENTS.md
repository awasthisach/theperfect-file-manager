# Requirements — The Perfect

Status definitions:
- `SANDBOX-VERIFIED`: Implemented in code AND verified by recorded command output inside the AI Studio Linux sandbox (`docs/PHASE_<N>_EVIDENCE.md`), but not yet verified on GitHub Actions CI or owner hardware.
- `REAL`: Verified both in code and on owner-controlled CI / target Android device.
- `PLANNED`: Specified for an upcoming phase; not yet implemented.
- `NOT VERIFIED`: Not yet executed or unverifiable in the current environment (e.g., on-device `libsqlcipher.so` encryption, GitHub Actions CI, physical device).

> Product Claims Discipline (`OD-12`): Never claim AI/neural search, multi-cloud, scheduled cloud backup, full OCR body search, or on-demand delivery.

---

## Phase 0 — Foundation, Architecture & Governance

| ID | Requirement | Acceptance Criteria | Status |
|---|---|---|---|
| REQ-P0-01 | Clean 14-module Gradle skeleton (`app`, `core-*`, `feature-*`, `core-testing`) with acyclic dependency graph | All 14 modules resolve in Gradle and compile debug artifacts cleanly without cycles | SANDBOX-VERIFIED (`docs/PHASE_0_EVIDENCE.md`) |
| REQ-P0-02 | Strictly pinned Gradle version catalog (`gradle/libs.versions.toml`) | Zero dynamic versions (`+`, ranges), zero unused aliases, zero Hilt plugin | SANDBOX-VERIFIED — Static Check (`VersionCatalogPolicyTest`, `docs/PHASE_0_EVIDENCE.md`) |
| REQ-P0-03 | Privacy-safe backup manifest baseline | `android:allowBackup="false"`, `backup_rules.xml` and `data_extraction_rules.xml` exclude all domains | SANDBOX-VERIFIED — Static XML Check (`ManifestSecurityPolicyTest`, `docs/PHASE_0_EVIDENCE.md`); Android OS runtime backup behaviour: NOT VERIFIED |
| REQ-P0-04 | Foundational documentation | `REQUIREMENTS.md`, `THREAT_MODEL.md`, `OWNER_DECISIONS.md`, `PERMISSIONS.md`, `DATA_MAP.md`, `RELEASE_READINESS.md`, `REBUILD_INSTRUCTIONS.md`, `decisions/ADR-0001-architecture-and-di.md` exist and contain no false claims | SANDBOX-VERIFIED (`docs/PHASE_0_EVIDENCE.md`) |
| REQ-P0-05 | CI workflow for Lint + Unit Tests | `.github/workflows/ci.yml` defines deterministic lint + unit tests without `--refresh-dependencies`; local sandbox runs `lintDebug` and `testDebugUnitTest` across all modules | Sandbox Lint + Unit Tests: SANDBOX-VERIFIED; Remote GitHub Actions: NOT VERIFIED |

---

## Phase 1 — Encrypted Data Layer (`core-data`, `core-model`, `app`)

| ID | Requirement | Acceptance Criteria | Status |
|---|---|---|---|
| REQ-P1-01 | Owner branding, package & `minSdk 26` (`OD-03`, `OD-16`) | Product name `"The Perfect"`, `:app` `applicationId` and `namespace` = `"com.theperfectfilemanager"`, library modules `"com.theperfect.*"`, `minSdk = 26` across all 14 modules, zero old/template package prefixes in code or Gradle scripts | SANDBOX-VERIFIED — Static Check (`VersionCatalogPolicyTest`, `ManifestSecurityPolicyTest`, `docs/PHASE_1_EVIDENCE.md`) |
| REQ-P1-02 | Manual composition root (`OD-02`) | Single `AppGraph` class in `:app` (`com.theperfectfilemanager.AppGraph`), zero Hilt plugins/dependencies | SANDBOX-VERIFIED — Build & Static Check (`AppGraph.kt`, `VersionCatalogPolicyTest`, `docs/PHASE_1_EVIDENCE.md`) |
| REQ-P1-03 | Encrypted Room + SQLCipher factory | Single DB name (`the_perfect_vault.db`), `SupportOpenHelperFactory` (`net.zetetic:sqlcipher-android:4.22.0`, bumped from `4.6.1` via `e448475`), key validation/wipe, zero legacy plaintext DB fallback, zero destructive migration fallback | Build, key-material unit tests & static source check: historical `4.6.1` in `docs/PHASE_1_EVIDENCE.md`, current `4.22.0` in Android CI run `51687134533` (`95873cd`); **On-device SQLCipher AES-256 encryption & wrong-key rejection: NOT VERIFIED** |
| REQ-P1-04 | Exported Room schemas & tested migrations (`OD-06`) | `exportSchema = true`, `1.json` and KSP-exported `2.json` committed under `core-data/schemas/`, `MIGRATION_1_2` verified on unencrypted SQLite (`sqlite-bundled-jvm`) preserving data and matching `2.json` schema parity | SANDBOX-VERIFIED — Unencrypted SQLite Logic Test (`DatabaseMigrationAndForeignKeyTest`, `docs/PHASE_1_EVIDENCE.md`) |
| REQ-P1-05 | Foreign keys & WAL mode (`OD-06`) | `PRAGMA foreign_keys = ON` configured in `ForeignKeyEnforcementCallback` and verified on unencrypted SQLite (`sqlite-bundled-jvm`: orphan insert rejected, parent delete cascades, `PRAGMA foreign_key_check` clean, WAL checkpoint clean) | SANDBOX-VERIFIED — Unencrypted SQLite Logic Test (`DatabaseMigrationAndForeignKeyTest`, `docs/PHASE_1_EVIDENCE.md`) |

---

## Phase 2 — Key Management & Encrypted Vault (`core-security`, `feature-vault`)

| ID | Requirement | Acceptance Criteria | Status |
|---|---|---|---|
| REQ-P2-01 | Compromised-process-aware auth-bound Keystore key (`OD-05`) | Vault data key wrapped by Keystore KEK with `setUserAuthenticationRequired(true)` (biometric or device credential); passphrase option (`PBKDF2WithHmacSHA256`, 600k iterations + AES-256-GCM) and HKDF subkeys + AEAD file blob cipher | SANDBOX-VERIFIED — Unit & Static Checks (`docs/PHASE_2_EVIDENCE.md`); **Android Keystore TEE/StrongBox hardware execution: NOT VERIFIED** |
| REQ-P2-02 | Lockout policy & no sole-PIN gate (`OD-05`) | 4–6 digit PIN alone forbidden (`PassphrasePolicy`); persisted exponential lockout (5 failures → 30s..30m cap, restart-persistent, clock-rollback resistant, auto-wipe disabled) covered by unit tests that fail if removed | SANDBOX-VERIFIED — Unit Tests (`PassphrasePolicyAndWrapperTest`, `PersistedVaultLockoutControllerTest`, `docs/PHASE_2_EVIDENCE.md`) |
| REQ-P2-03 | Vault lock lifecycle | Locks on explicit user action or inactivity timeout; closes active DB session and wipes active key material handles on lock; enforces lock state in domain layer | SANDBOX-VERIFIED — Unit Tests (`VaultSessionControllerTest`, `docs/PHASE_2_EVIDENCE.md`) |

---

## Phase 3 — File Browser, Import & Export (`core-storage`, `feature-browser`)

| ID | Requirement | Acceptance Criteria | Status |
|---|---|---|---|
| REQ-P3-01 | SAF browsing + scoped All-Files Access search (`OD-04`, `OD-20`) | SAF is used for user-selected folder browsing; optional `MANAGE_EXTERNAL_STORAGE` is used in the personal-use build for direct folder browsing and filesystem-path search indexing. SAF URI indexing is not part of v1; Play declaration remains pending (`OD-21`). | IMPLEMENTED (personal-use scope; Play distribution STOP) |
| REQ-P3-02 | Safe staged import/export | Stages writes to temporary files before atomic move; no direct writes to final destination paths | PLANNED |
| REQ-P3-03 | Safe duplicate review | Explicit user selection only; never auto-select all-but-oldest | PLANNED |

---

## Phase 4 — Consistent Local Backup & Staged Restore (`core-backup`)

| ID | Requirement | Acceptance Criteria | Status |
|---|---|---|---|
| REQ-P4-01 | Write-barrier consistent snapshot | Acquires exclusive write barrier, checkpoints WAL, bundles DB + vault payload atomically with integrity manifest; scheduled cloud backup disabled (`OD-14`) | PLANNED |
| REQ-P4-02 | Staged & integrity-checked restore | Extracts to staging dir → opens DB → `PRAGMA integrity_check` → `PRAGMA foreign_key_check` → atomic swap | PLANNED |
| REQ-P4-03 | Crash/fault-injection tests | Simulates corruption, failed integrity check, and mid-restore crash; active vault remains intact | PLANNED |

---

## Phase 5 — On-Device OCR & Local Search (`core-ocr`, `core-search`, `feature-search`)

| ID | Requirement | Acceptance Criteria | Status |
|---|---|---|---|
| REQ-P5-01 | Honest on-device ML Kit OCR (Latin + Devanagari) | Reports actual ML Kit readiness states only; never hardcodes confidence `1.0` or fake `isModelReady = true` | PLANNED |
| REQ-P5-02 | Durable per-job cancellable OCR queue | Survives process death; cancels individual jobs without global boolean cancel flag | PLANNED |
| REQ-P5-03 | Local paged & normalized search | Deterministic query normalization + strict paging (no unbounded list materialization); strictly honors `OD-12` (no AI/neural search or unverified full-body claims) | PLANNED |

---

## Phase 6 — Least-Privilege Google Drive (`core-drive`)

| ID | Requirement | Acceptance Criteria | Status |
|---|---|---|---|
| REQ-P6-01 | `drive.appdata` only (`OD-09`, `OD-13`) | Google Drive only; uses least-privilege `drive.appdata` hidden app folder for encrypted backups (`drive.file` not used); never accesses unrelated user Drive files; no restricted scopes | PLANNED |
| REQ-P6-02 | Token lifecycle & explicit revocation | Handles refresh/expiry and distinguishes local disconnect from OAuth grant revocation | PLANNED |
| REQ-P6-03 | Resumable upload & staged download | Verified against deterministic HTTP fakes; downloads stage before atomic rename | PLANNED |

---

## Phase 7 — Settings, Privacy Policy & Accessibility (`feature-settings`, `app`)

| ID | Requirement | Acceptance Criteria | Status |
|---|---|---|---|
| REQ-P7-01 | In-app Privacy Policy matching `DATA_MAP.md` | Exact 1:1 parity with `docs/DATA_MAP.md`; zero draft markers or placeholders | PLANNED |
| REQ-P7-02 | Zero PII/path logging in release | File names, paths, and tokens never logged at info level; debug logging off in release | PLANNED |
| REQ-P7-03 | Accessibility & Material 3 compliance | 48dp touch targets, content descriptions, edge-to-edge insets, adaptive layouts | PLANNED |

---

## Phase 8 — Release Candidate & Real-Device Verification

| ID | Requirement | Acceptance Criteria | Status |
|---|---|---|---|
| REQ-P8-01 | Signed release build, SBOM, exact-SHA license/ORT gate & human approvals (`OD-07`, `OD-11`) | Human legal review of licenses (28 binary-only Google SDK entries: `PENDING-HUMAN-LEGAL`) + human Play Console declaration (`TBD`) | PLANNED (`STOP` / `PENDING-HUMAN-LEGAL`) |
| REQ-P8-02 | Real-device journeys, on-device SQLCipher/Keystore verification & performance (`OD-17`) | Executed on physical Android hardware (never synthetic/Robolectric benchmarks) | PLANNED |
