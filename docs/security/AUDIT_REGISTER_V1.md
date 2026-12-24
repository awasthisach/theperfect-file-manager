# Security & Release Audit Register v1.2

**Repository:** `awasthisach/theperfect-file-manager`
**Register baseline:** `main` at `95873cd` (post-PR #89)
**Updated:** 2026-12-24
**Scope:** Consolidated engineering register from prior audit evidence, merged PR verification, and live source review. This is not a penetration test, legal approval, or device certification.

## Status definitions

- **CLOSED** — code and CI/test evidence support closure on the audited baseline.
- **OPEN-CODE** — source change or additional code-level test/review remains.
- **OPEN-DOC** — documentation correction remains.
- **OPEN-OWNER** — owner/legal decision required; do not decide autonomously.
- **DEVICE** — requires physical Android hardware or representative device execution.
- **TO-VERIFY** — evidence is incomplete; do not infer absence or safety.
- **NOT-REPRODUCED** — issue could not be reproduced; test evidence attached.

## Merged remediation ledger (`b42771a` → `95873cd`)

| PR | Commit | Change | Status |
|---|---|---|---|
| #71 | `9f76d9e` | Manual CodeQL Java/Kotlin workflow | MERGED (CI + CodeQL green) |
| #72 | `606b016` | FolderDao replace/upsert cascade data-loss fix | MERGED |
| #73 | `088ce5e` | Vault restore journal rollback evidence fix | MERGED |
| #74 | `e19d32d` | VaultUiViewModel fatal/cancellation boundary tests | MERGED |
| FB-001 | `577754d` | Browser async listing staleness & cancellation | MERGED |
| FB-002 | `c65f56b` | Search concurrency & `NonCancellable` exclusion purge | MERGED |
| #84 | `2c0a652` | Backup encrypted staging before SAF picker (`ON_STOP` lock) | MERGED |
| #85 | `3d4a590` | `SessionBoundIndexStores` delegations, session invalidation, concurrent lock tests (B2) | MERGED (CI + CodeQL green) |
| #87 | `d2d3e71` | Zip Slip guard (`Path.normalize().startsWith` + `canonicalPath` + symlink rejection + `CREATE_NEW`) (CodeQL #1) | MERGED (CI + CodeQL green) |
| #86 | `625be72` | Settings/Search cancellation, `finally` busy reset, retry-safe wipe (B3/SET-001) | MERGED (CI + CodeQL green) |
| #75 | `ff938f3` | SAF grant-store atomic replace, temp cleanup & failure-injection tests | MERGED (CI + CodeQL green) |
| #76 | `2fa36f7` | SAF grant-store read/parse failure preservation & duplicate/count tests | MERGED (CI + CodeQL green) |
| #80 | `52ac0f2` | Backup exporter symlink boundary, `onEnter` no-follow & loop/broken-link tests | MERGED (CI + CodeQL green) |
| #78 | `14fe9e0` | CycloneDX SBOM JSON/XML validation, SHA-256 summary & 30-day upload | MERGED (CI + CodeQL green) |
| #79 | `65e23e9` | `androidx.exifinterface` `1.4.2` + `robolectric` `4.18.1` + JPEG/PNG/malformed tests | MERGED (CI + CodeQL green) |
| #77 | `74a9b04` | Security audit register consolidated to v1.1 | MERGED (CI + CodeQL green) |
| #88 | `c8183d9` | Restore staging SHA-256 digest binding & `CancellationException` rethrow (`COREBACKUP-002`, `RESTORE-CANCEL`) | MERGED (CI + CodeQL green) |
| #89 | `95873cd` | SQLCipher snapshot key validation, wiped `CharArray`, sanitized attach/export/detach errors, probe key wipe & `SEC-M` contract | MERGED (CI + CodeQL green; Codex review resolved) |

**Test-evidence note:** Earlier PR #76 did not preserve a red-run artifact on its original commit; subsequent failure-injection tests were added and verified in CI on `2fa36f7`.

## Security and storage

| ID | Finding / control | Status | Evidence / next action |
|---|---|---|---|
| CODEQL-1 | CodeQL `java/zipslip` (High) in `VaultBackupArchive.kt:101`. | CLOSED (code/CI) | Remediated in PR #87 (`d2d3e71`) with explicit `Path.normalize().startsWith` + `canonicalPath.startsWith(rootPrefix)` guards, NUL/control/drive-prefix checks, symlink segment rejection, and atomic `CREATE_NEW` open. Re-verify alert closed on GitHub Security tab. |
| COREBACKUP-002 | Staged backup snapshot, envelope, manifest, and blobs were not cryptographically digest-bound between `stage()` and `confirmAndSwap()`. | CLOSED (unit/CI) | PR #88 (`c8183d9`) records SHA-256 digests (`StagedSnapshotDigests`), rejects symlinks, and re-verifies with `MessageDigest.isEqual` before envelope read and before session close/swap; mutation tests added. |
| RESTORE-CANCEL | Broad `catch (_: Exception)` blocks in `VaultRestoreService.stage()` / `confirmAndSwap()` could swallow `CancellationException`. | CLOSED (unit/CI) | PR #88 (`c8183d9`) explicitly rethrows `CancellationException` in `stage()` (clearing staging), `swap()`, and post-swap probe catches, with regression test. |
| SQLCIPHER-KEY-LIT | `EncryptedDatabaseFactory.exportEncryptedSnapshot()` interpolated raw hex key literal without validation/error sanitization. | CLOSED (code/policy CI) / DEVICE | PR #89 (`95873cd`) validates `>= 32`-byte non-zero key, wipes hex `CharArray` in `finally`, sanitizes attach/export/detach `RuntimeException`s into `IOException`s, preserves primary errors, and wipes `SqlCipherSnapshotProbe` `keyCopy` on factory failure. Native SQLCipher runtime test remains DEVICE. |
| SEC-A | File-based lockout counter is resettable by clearing app data; app restart alone does not reset it. | OPEN-OWNER | Residual limitation documented under OD-05; evaluate Keystore-bound counter as a separately scoped enhancement. |
| SEC-B | PBKDF2 600k (bounded 600k–1.2M in `c74c26e`) is not memory-hard. | OPEN-CODE | Documented trade-off; assess Argon2id migration separately with compatibility and recovery plan. |
| SEC-C | Broad `Throwable`/`Exception` catches across modules may swallow cancellation or fatal conditions. | OPEN-CODE | Key paths fixed in PRs #74, #86, #88, FB-001, FB-002; full-repository sweep remains open for non-critical paths. |
| SEC-D | Plaintext temporary files/cache artifacts across OCR, preview and restore paths. | TO-VERIFY | `decryptFileVerified()` stages plaintext in `.stage.tmp` and cleans on exception; verify no production misuse and orphan-file cleanup on process death. |
| SEC-E | OCR extracted text persistence and at-rest protection. | DEVICE / TO-VERIFY | SQLCipher factory wiring exists; on-disk encryption and wrong-key rejection require native-device verification. |
| SEC-F | Sensitive filenames, paths, tokens or secrets in first-party logs. | CLOSED (first-party static source scan) | First-party source uses minimal enum-only warning logging. Does not certify transitive third-party SDKs or runtime log capture. |
| SEC-G | Symlink boundary during backup export and archive extraction. | CLOSED (unit/CI) / TOCTOU residual | Export `onEnter` no-follow + canonical check (PR #80, `52ac0f2`) and extract symlink rejection + `CREATE_NEW` (PR #87, `d2d3e71`) merged. Native open-time `O_NOFOLLOW` on source read remains a residual hardening item. |
| SEC-H | SAF persisted grant storage corruption and atomic update safety. | CLOSED (unit/CI) / DEVICE | Atomic replace + temp cleanup (PR #75, `ff938f3`) and fail-closed read/parse preservation (PR #76, `2fa36f7`) merged. Picker/reboot persistence remains DEVICE. |
| SEC-I | Vault blob write atomicity and temporary file cleanup. | TO-VERIFY | Atomic staging/rename implementation exists; complete failure-injection and crash cleanup review remains. |
| SEC-J | Restore journal crash recovery and staging cleanup. | CLOSED (PR #73) / OPEN adversarial tests | PR #73 (`088ce5e`) merged; expand deterministic crash-point tests across all swap/rollback phases. |
| SEC-K | Search access policy for SAF and privacy documentation consistency. | OPEN-OWNER | SEC-007 scope/wording requires owner decision; do not infer policy. |
| SEC-L | Vault wipe / key destruction semantics. | OPEN-OWNER | M-1 follow-up and threat-model scope require explicit owner decision. |
| SEC-M | Streaming decryption output contract. | CLOSED (contract documented) | PR #89 (`95873cd`) explicitly documents `decryptStream` partial-output behavior (legacy V1 `Cipher.update()` and chunked V2) and directs callers to unexposed/temporary sinks or `decryptFileVerified`. |
| B2 | `SessionBoundIndexStores` omitted 5 delegating overrides. | CLOSED (unit/CI) | PR #85 (`3d4a590`) delegates all 5 methods with lock, stale-session invalidation, and concurrent-lock tests. |
| B3/SET-001 | Settings cancellation swallowing, stuck busy flag, and wipe cleanup cancellation. | CLOSED (unit/CI) | PR #86 (`625be72`) rethrows cancellation, resets `isIndexBusy` in `finally`, preserves FB-002 `NonCancellable` exclusion purge, and adds `ensureActive()` checkpoints in `deleteEntireIndex()`. |

## Android platform and permissions

| ID | Finding / control | Status | Evidence / next action |
|---|---|---|---|
| A-01 | `MANAGE_EXTERNAL_STORAGE` declared for personal-use mode. | OPEN-OWNER | S-2 / OD-20 permit personal use; OD-21 Play declaration remains mandatory before public distribution. |
| A-02 | `android:allowBackup="false"`. | CLOSED (static) | Present in app manifest. OS-level behavior still DEVICE. |
| A-03 | Legacy and modern backup rules exclude root, file, database, shared preferences and external domains. | CLOSED (static) | XML inspected; actual OS backup/transfer behavior remains DEVICE. |
| A-04 | No app-level INTERNET permission in app manifest. | TO-VERIFY | Re-check merged manifest and all variants before asserting offline guarantee. |
| A-05 | Single exported launcher activity. | CLOSED (static) | Manifest shows exported MainActivity with MAIN/LAUNCHER intent filter; re-check merged manifest for variants. |
| A-06 | `FLAG_SECURE` policy for Vault and browser surfaces containing unlocked Vault data. | DEVICE | Policy and UI synchronization wiring exist; physical screenshot, screen recording and Recents behavior not tested. |
| A-07 | SAF permission lifecycle, provider errors and reboot persistence. | DEVICE / TO-VERIFY | Persistence hardening merged via PRs #75/#76; real provider variance and reboot persistence remain DEVICE. |

## Dependencies, CI and governance

| ID | Finding / control | Status | Evidence / next action |
|---|---|---|---|
| I-01 | Dependency versions pinned in version catalog. | CLOSED (static) | Dynamic versions blocked in CI (`ci.yml`). |
| I-02 | `androidx.exifinterface` pinned at 1.0.0. | CLOSED (CI) | Upgraded to stable `1.4.2` with Robolectric `4.18.1` JPEG/PNG/malformed tests in PR #79 (`65e23e9`). |
| I-03 | Compose BOM age / compatibility. | OPEN-CODE | Review against current Compose dependencies separately; avoid opportunistic mass upgrades. |
| I-04 | SQLCipher version mismatch between docs and version catalog. | CLOSED (docs) | Current docs (`RELEASE_READINESS.md`, `REQUIREMENTS.md`, `DATA_MAP.md`) reference `4.22.0` with CI evidence (`95873cd`, run `51687134533`); dated historical records (`PHASE_1_EVIDENCE.md`, `PLATFORM_VERIFICATION.md`, `ADR-0002`) preserve `4.6.1` with dated `4.22.0` addenda (`e448475`). |
| I-05 | Gradle/deprecation warnings and future build compatibility. | TO-VERIFY | Capture current CI warning output and classify actionable warnings. |
| CI-01 | GitHub Actions actions pinned to full commit SHAs. | CLOSED (static) | Verified in `ci.yml` and `codeql.yml`. |
| CI-02 | Debug/release CI signing uses ephemeral credentials. | CLOSED (CI) | Production signing key remains owner-controlled outside CI/repo. |
| CI-03 | Debug APK artifact workflow. | CLOSED (CI) | 7-day retention internal testing artifact. |
| CI-04 | CI reports artifact. | CLOSED (CI) | `if: always()` upload for lint/unit reports. |
| CI-05 | Advanced CodeQL workflow (`java-kotlin`). | CLOSED (CI) | Active on `main`, PRs, and weekly schedule (`9f76d9e`). |
| CI-06 | Default CodeQL disabled / single workflow. | CLOSED (prior audit evidence) | Confirm only intended CodeQL workflow remains active. |
| CI-07 | Repository ruleset (`protect-main`). | CLOSED (API verified) | Active rules: `pull_request`, `required_status_checks`, `non_fast_forward`, `deletion`, `required_review_thread_resolution`. |
| CI-08 | CodeQL alerts API accessibility. | OPEN-OWNER | Token receives HTTP 403 on alerts endpoints; grant App read permissions for automated alert triage. |
| CI-09 | Stale Dependabot PRs. | CLOSED (verified) | Zero open Dependabot PRs on `main` (`95873cd`). |
| CI-SBOM | CycloneDX SBOM generation, validation & upload. | CLOSED (CI) | PR #78 (`14fe9e0`) validates JSON/XML, records SHA-256 summary, and uploads `cyclonedx-sbom` (30 days, `if-no-files-found: error`). |
| GOV-01 | Previous open Draft PR queue (#72–#76, #78–#80, #85–#89). | CLOSED | All synced to `main`, CI/CodeQL verified green, and merged cleanly. |
| GOV-02 | PR #76 original red-run evidence absent. | CLOSED (noted) | Honestly recorded above; failure-injection coverage added on `2fa36f7`. |

## Privacy, backup and product claims

| ID | Finding / control | Status | Evidence / next action |
|---|---|---|---|
| P-01 | Offline/no-network claim. | TO-VERIFY | First-party production source scan found no network clients/APIs; version catalog/build files show no explicit networking SDK. App manifest declares no INTERNET permission; `core-ocr` requests removal of INTERNET and ACCESS_NETWORK_STATE introduced by ML Kit transitive manifests. Merged-manifest output and resolved transitive dependency graph have not been inspected, so do not claim the APK is proven offline. |
| P-02 | Analytics/crash-reporting SDKs and data collection. | TO-VERIFY | No first-party source calls or explicit Firebase Analytics/Crashlytics dependencies were found in the audited source/build files. Transitive SDK graph, merged manifest and runtime initialization are not fully verified; do not claim zero third-party telemetry. |
| P-03 | Backup outer-container metadata may remain visible even when payload is encrypted. | OPEN-DOC | Ensure privacy wording accurately distinguishes encrypted payload from archive/container metadata. |
| P-04 | Backup destination is user-selected. | CLOSED (static) | Confirmed by current architecture; device SAF flow remains DEVICE. |
| P-05 | Privacy policy placeholders and contact details. | OPEN-OWNER | Human owner/legal review; personal-use deferral under OD-20/OD-22 does not authorize invented values. |
| P-06 | Drive backup is planned but excluded from v1. | OPEN-DOC | Keep docs/UI truthful; OD-13/OD-14/OD-09 gate later work. |

## Feature verification

| ID | Feature | Status | Evidence / next action |
|---|---|---|---|
| F-01 | Vault setup, passphrase and biometric code paths. | DEVICE | Source/tests exist; verify actual Keystore and BiometricPrompt hardware. |
| F-02 | Auto-lock on background/ON_STOP. | CLOSED (code) / DEVICE | PR #39 evidence exists; verify real process lifecycle and configured idle timeout on device. |
| F-03 | Lockout after repeated failures. | CLOSED (code) / OPEN residual | Five-failure policy exists; file-based reset limitation is SEC-A. |
| F-04 | Encrypted backup snapshot and blob export. | DEVICE | Unit/source evidence exists; verify real storage and key handling on device. |
| F-05 | Restore verify-stage-swap-rollback. | OPEN pending PR #73 / DEVICE | PR #73 green but unmerged; crash/power-loss tests and real device restore remain. |
| F-06 | Browser SAF and direct all-files access. | DEVICE / TO-VERIFY | Static source reviewed; test provider variance, denied permission, removable storage and reboot. |
| F-07 | Internal storage and SD-card enumeration. | DEVICE | Physical removable media required. |
| F-08 | Latin and Devanagari OCR. | DEVICE | Device OCR tests required; validate real documents and accuracy. |
| F-09 | Search UI behavior and result isolation. | TO-VERIFY | Complete UI interaction and privacy-isolation pass required. |
| F-10 | Semantic search. | OPEN-OWNER | Owner-approved direction exists, but product wording and readiness claims remain gated by OD-12/OD-15 and model-license review. |
| F-11 | Settings: excluded folders, delete/index controls and privacy behavior. | TO-VERIFY | End-to-end UI/data behavior review required. |
| F-12 | Google Drive integration. | OPEN-OWNER | Not part of v1; OD-09 written scope confirmation required before Phase 6. |
| F-13 | Scheduled cloud backup. | CLOSED (policy) | Disabled by OD-14; do not add in v1. |

## Documentation and legal gates

| ID | Finding | Status | Required action |
|---|---|---|---|
| D-01 | Duplicate/misleading OD-08 references. | OPEN-DOC | Reconcile references against canonical owner decisions. |
| D-02 | PERMISSIONS document cross-reference inaccuracies. | OPEN-DOC | Correct OD-06/OD-21 references and permission-policy precedence. |
| D-03 | Semantic-search UI wording. | OPEN-OWNER | Owner must approve exact product wording. |
| D-04 | Embedding model license. | OPEN-OWNER | Human license verification before shipping/sharing S3. |
| D-05 | Privacy draft branding/placeholders. | OPEN-DOC / OPEN-OWNER | Correct product name; owner/legal supplies dates, developer identity and contact values. |
| D-06 | Google Drive backup scope claims. | OPEN-DOC | State Drive is excluded from v1. |
| D-07 | Debug APK ephemeral key tester note. | OPEN-DOC | Explain debug APK signing is not a production identity. |
| D-08 | All-files permission optional/declinable. | OPEN-DOC | Explain degraded functionality and SAF fallback honestly. |
| LEG-01 | Repository LICENSE and binary-only Google SDK terms. | OPEN-OWNER | OD-07 is human/legal STOP; do not choose or add a license autonomously. |
| LEG-02 | Google Play all-files declaration. | OPEN-OWNER | OD-21 required before Play/public distribution. |
| LEG-03 | Privacy policy contact and public URL. | OPEN-OWNER | OD-22 deferred for personal use; obtain real values before sharing. |

## Device-only verification gate

The following must remain **NOT VERIFIED** until tested on representative physical Android hardware:

1. Android Keystore auth-bound keys, TEE/StrongBox backing and permanent invalidation recovery.
2. BiometricPrompt behavior with actual enrolled biometrics and device credential.
3. SQLCipher native `libsqlcipher.so` on-disk encryption and wrong-key rejection.
4. Backup/restore success, tamper rejection, process death and power-loss recovery.
5. SAF picker, persisted URI grant survival across reboot, provider failures and removable SD cards.
6. `FLAG_SECURE` screenshot, recording and Recents-thumbnail behavior.
7. Latin/Devanagari OCR quality, PDF/image handling, cancellation and memory use.
8. SD-card enumeration and permission denial/revocation behavior.
9. Embedding inference performance, battery and thermal impact.
10. Accessibility, TalkBack, font scaling and localization on device.

## Prior closed implementation items

The following previously tracked items have implementation/CI evidence in earlier audit history. They are not a substitute for a full re-audit if their code changes:

- AUD-02 ON_STOP lock (PR #39)
- AUD-09 settings IO dispatcher (PR #33)
- AUD-11 passphrase UI; AUD-16 Hindi strings (PR #36)
- AUD-17 blob delete extraction (PR #37)
- P-1 repeated-block passphrase rejection (PR #38)
- M-1 resetVaultKeys documentation (PR #40)
- M-2 streamed embeddings (PR #41)
- M-3 per-file OCR lookup (PR #42)
- L-2 biometric exception handling (PR #43)
- B-1 ZIP-slip guard (PR #44)
- B-2a encrypted snapshot (PR #52)
- B-2b exporter (PR #53)
- B-2c backup service/settings (PR #58)
- B-3a backup DB key unwrap (PR #59)
- B-3b backup verifier authenticates blobs (PR #60)
- B-3c-1 swap rollback (PR #61)
- B-3c-2a restore service (PR #63)
- B-3c-2b restore UI (PR #64)
- SEC-005 restore live Vault passphrase (PR #68)
- F-05 debug APK artifact (PR #69)
- R-06 Trims heading fix (PR #70)

## Audit completion criteria

This register is a controlled status ledger, not a declaration of release readiness. Before release consideration:

1. Merge reviewed fixes only after latest-head CI is green and conflict status is clean.
2. Complete remaining merged-manifest/transitive-dependency verification, plaintext-temp process-death cleanup review, unresolved exception-handling fixes and dependency-advisory review.
3. Resolve OPEN-CODE items with narrowly scoped tests and one focused change per PR.
4. Resolve OPEN-DOC and OPEN-OWNER items with evidence or explicit owner/legal decisions.
5. Run the consolidated physical-device verification gate and record device/model/OS, test steps, results and limitations.
6. Re-audit the exact final `main` SHA; never carry forward a status from an older commit without checking whether the relevant code changed.
