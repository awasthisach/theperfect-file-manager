# Security & Release Audit Register v1.7

**Repository:** `awasthisach/theperfect-file-manager`
**Register baseline:** `main` at `c7daa28` (post-PR #111)
**Updated:** 2026-12-26
**Scope:** Consolidated engineering register from prior audit evidence, merged PR verification, packaged APK `aapt2` inspection, `releaseRuntimeClasspath` CycloneDX SBOM analysis, API 34 `x86_64` emulator reports, and live source review. This is not a penetration test, legal approval, or physical-device certification.

## Status definitions

- **CLOSED** — code and CI/test evidence support closure on the audited baseline.
- **OPEN-CODE** — source change or additional code-level test/review remains.
- **OPEN-DOC** — documentation correction remains.
- **OPEN-OWNER** — owner/legal decision required; do not decide autonomously.
- **EMULATOR-PASS** — passed on GitHub Actions API 34 `x86_64` emulator (`instrumented-reports`), not physical Android hardware.
- **DEVICE** — requires physical Android hardware or representative device execution.
- **TO-VERIFY** — evidence is incomplete; do not infer absence or safety.
- **NOT-REPRODUCED** — issue could not be reproduced; test evidence attached.

## Merged remediation ledger (`b42771a` → `c7daa28`)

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
| #90 | `1985ab3` | SQLCipher `4.22.0` doc alignment (`I-04`) with historical `4.6.1` preserved & audit register v1.2 | MERGED (CI + CodeQL green; Codex review resolved) |
| #91 | `a03cebb` | Packaged debug/release APK `aapt2` manifest verification (`A-04`, `A-05`, `P-01`) | MERGED (CI + CodeQL green) |
| #93 | `207516f` | `VersionCatalogPolicyTest` step-level `actions/upload-artifact` scoping & exact debug APK path check | MERGED (CI + CodeQL green; Codex review resolved) |
| #92 | `4860860` | Backup `manifest.txt` `format_version=1` + 4 KiB bound, `NOFOLLOW_LINKS`, verified journal `clear()`, durable `rolled_back` checkpoint retry & adversarial tests (`SEC-J`) | MERGED (CI + CodeQL green; Codex review resolved) |
| #94 | `1036fe8` | `VaultBlobFiles` control-char/drive-prefix/symlink rejection & `Throwable` temp cleanup in `AtomicFileMove`/`VaultBlobCipher` (`SEC-I`, `SEC-D`, `SEC-G`) | MERGED (CI `51694408508` + CodeQL `51694408511` green) |
| #95 | `bb3cb6b` | Docs parity (`D-01`, `D-02`, `D-05` branding, `D-06`, `D-07`, `D-08`, `P-03`, `P-06`) & audit register v1.3 | MERGED (CI `51695492728` + CodeQL `51695492653` green) |
| #96 | `3e17d48` | Extraction-time `4 KiB` `manifest.txt` cap (`ArchiveExtractLimits.maxManifestBytes`, case-insensitive) & cleanup regression tests | MERGED (PR CI `51696629916` + CodeQL `51696629905` green) |
| #97 | `11173a4` | Scoped `:app` `cyclonedxDirectBom` to `releaseRuntimeClasspath` (`434` → `174` components) + CI shipped/forbidden group assertions (`I-05`) | MERGED (CI `51698296130` + CodeQL `51698296183` green) |
| #98 | `bac079f` | `SearchUiViewModel.invalidateIndexConsumers()` immediately clears stale `results`/`hasSearched` on exclusion/deletion (`F-09`) | MERGED (PR CI `51698340851` + CodeQL `51698340849` green) |
| #99 | `d88e3f0` | `SEC-B`/`I-03` technical assessments (`TECHNICAL_ASSESSMENTS_SEC_B_AND_I_03.md`) & audit register v1.4 | MERGED (CI `51699879967` + CodeQL `51699879940` green) |
| #100 | `a104643` | Resolved 7 non-policy Lint warnings (`24` → `19` warnings, `0` errors) & recorded OSV scan (`0/162` advisories) | MERGED (CI `51701556854` + CodeQL `51701556782` green) |
| #101 | `8f71084` | Added `:core-ocr:connectedDebugAndroidTest` (`MlKitDeviceOcrTest`) to CI emulator job & `instrumented-reports` upload (`3/3` emulator tests green) | MERGED (main CI `51711559416` + CodeQL `51711559369` green) |
| #102 | `9dd7116` | Reconciled `RELEASE_READINESS.md` (3-tier status) and audit register v1.5 (Codex P2 resolved) | MERGED (main CI `51712998611` + CodeQL `51712998571` green) |
| #103 | `743f501` | Added `SEC-E` encrypted `OcrTextRecord` round-trip, raw-byte plaintext check, search & wrong-key test to `VaultSnapshotRoundTripTest` | MERGED (main CI `51794252575` + CodeQL `51794252648` green) |
| #104 | `1923277` | Serialized `VaultUiViewModel` preview generation/active ID/`_uiState` under `previewStateLock` for close, supersede & cancel races + 3 tests (§6.2; Codex P2 resolved) | MERGED (main CI `51798141851` + CodeQL `51798141799` green) |
| #105 | `da525b5` | Switched `VaultSnapshotRoundTripTest` to single session (`fileInventoryStore.upsertFile`) + per-test snapshot files & `-wal`/`-shm`/`-journal` sidecar cleanup | MERGED (PR CI `51798815987` green; exposed real WAL bug fixed in #106) |
| #106 | `0fa9a31` | Fixed real WAL `ATTACH` `IllegalStateException` (`SQLiteConnectionPool.reconfigure:271`) by exporting SQLCipher snapshots on an isolated non-WAL connection after `PRAGMA wal_checkpoint(FULL)` + sanitized error class/code tags + 5x repeat regression test | MERGED (main CI `51805351203` + CodeQL `51805351204` green; `5/5` emulator) |
| #107 | `a911dd8` | Added the P6 physical-device checklist and reconciled release readiness / audit register v1.6 to the post-#106 baseline | MERGED (documentation-only; Markdown table integrity checked in PR) |
| #108 | `4d7b683` | Removed unreachable duplicate `CancellationException` catch in `VaultUiViewModel` (no intended behavior change) | MERGED (post-merge Android CI `51836625807` + CodeQL `51836625769` green) |
| #109 | `9d80625` | Reconciled release-readiness, audit, owner-decision and physical-device documentation to the post-#108 baseline | MERGED (documentation-only) |
| #110 | `049c6e0` | SEC-K: clear visible search results and block new search after All-Files Access revocation; retain on-disk index honestly; SAF browsing-only scope | MERGED (PR CI `51866211895` + CodeQL `51866211855` green) |
| #111 | `c7daa28` | SEC-L: crash-recoverable full Vault wipe with durable intent, restore/backup/session exclusion, verified data/key cleanup, UI confirmation and restart retry | MERGED (PR CI `51895713458` + CodeQL `51895713418`; main Android CI `51896656775` + CodeQL `51896656792` all green) |

**Test-evidence note:** Earlier PR #76 did not preserve a red-run artifact on its original commit; subsequent failure-injection tests were added and verified in CI on `2fa36f7`. PR #91 initially passed cached `:app:testDebugUnitTest`; PR #92 ran `:app:testDebugUnitTest` uncached and exposed the naive `apk/release` substring check in `VersionCatalogPolicyTest`, fixed in PR #93 (`207516f`).

**Current baseline verification (`c7daa28`, 2026-12-26):** Android CI `51896656775` and CodeQL `51896656792` completed successfully. CI artifacts report `372` JVM tests (`0` failures/errors/skips), `5` API 34 emulator tests (`0` failures/errors/skips), `38` lint warnings (`0` errors), and a CycloneDX SBOM with `174` components / `175` dependency entries. Physical-device and Security UI alert-closure verification remain separate gates.
## Security and storage

| ID | Finding / control | Status | Evidence / next action |
|---|---|---|---|
| CODEQL-1 | CodeQL `java/zipslip` (High) in `VaultBackupArchive.kt:101`. | CLOSED (code/CI) | Remediated in PR #87 (`d2d3e71`) with explicit `Path.normalize().startsWith` + `canonicalPath.startsWith(rootPrefix)` guards, NUL/control/drive-prefix checks, symlink segment rejection, and atomic `CREATE_NEW` open. Re-verify alert closed on GitHub Security tab. |
| COREBACKUP-002 | Staged backup snapshot, envelope, manifest, and blobs were not cryptographically digest-bound between `stage()` and `confirmAndSwap()`. | CLOSED (unit/CI) | PR #88 (`c8183d9`) records SHA-256 digests (`StagedSnapshotDigests`), rejects symlinks, and re-verifies with `MessageDigest.isEqual` before envelope read and before session close/swap; mutation tests added. |
| RESTORE-CANCEL | Broad `catch (_: Exception)` blocks in `VaultRestoreService.stage()` / `confirmAndSwap()` could swallow `CancellationException`. | CLOSED (unit/CI) | PR #88 (`c8183d9`) explicitly rethrows `CancellationException` in `stage()` (clearing staging), `swap()`, and post-swap probe catches, with regression test. |
| SQLCIPHER-KEY-LIT | `EncryptedDatabaseFactory.exportEncryptedSnapshot()` interpolated raw hex key literal without validation/error sanitization and hit WAL `ATTACH` `IllegalStateException`. | CLOSED (code/CI) / EMULATOR-PASS / DEVICE | PR #89 (`95873cd`) validates `>= 32`-byte non-zero key, wipes hex `CharArray` in `finally`, sanitizes errors, and wipes `SqlCipherSnapshotProbe` `keyCopy`. PR #106 (`0fa9a31`) exports snapshots on an isolated non-WAL connection after `PRAGMA wal_checkpoint(FULL)` (eliminating `SQLiteConnectionPool.reconfigure:271` `IllegalStateException`) and appends safe `[ClassName code=N]` tags. `VaultSnapshotRoundTripTest` passes `3/3` (`main` CI `51805351203`); physical hardware remains DEVICE. |
| SEC-A | File-based lockout counter is resettable by clearing app data; app restart alone does not reset it. | OPEN-OWNER | Residual limitation documented in `THREAT_MODEL.md` and `OWNER_DECISIONS.md` under OD-05; evaluate Keystore-bound counter as a separately scoped enhancement. |
| SEC-B | PBKDF2 600k (bounded 600k–1.2M in `c74c26e`) is not memory-hard. | OPEN-CODE (assessed) | Migration design, parameter targets, license gate (`OD-07`), and compatibility plan documented in `docs/security/TECHNICAL_ASSESSMENTS_SEC_B_AND_I_03.md`. |
| SEC-C | Broad `Throwable`/`Exception` catches across modules may swallow cancellation or fatal conditions. | CLOSED (critical paths) / TO-VERIFY non-critical | Repo-wide `git grep` audit completed across core/feature/app modules: critical paths rethrow `CancellationException` and preserve primary errors (PRs #74, #86, #88, #89, #94, #104, FB-001, FB-002). |
| SEC-D | Plaintext temporary files/cache artifacts across OCR, preview and restore paths. | CLOSED (static/unit) / DEVICE | `decryptFileVerified()` has zero production callers (preview uses in-memory `decryptBytes`; verifier uses in-memory `DigestCountingDiscardStream`). `VaultBackupExportCoordinator.discardOrphans()` runs from `AppShell`. `AtomicFileMove` & `VaultBlobCipher` clean temp files on `Throwable` (PR #94, `1036fe8`). Process-death flash/OS verification remains DEVICE. |
| SEC-E | OCR extracted text persistence and at-rest protection. | EMULATOR-PASS / DEVICE | PR #103 (`743f501`) + PR #106 (`0fa9a31`): `VaultSnapshotRoundTripTest.ocrTextRecord_roundTripsInEncryptedSnapshot_hidesPlaintext_andRejectsWrongKey` passes on API 34 `x86_64` emulator (`main` CI `51805351203`), verifying `OcrTextRecord` round-trip, `searchReadyByExtractedText()`, absence of Latin/Devanagari sentinels and filename in raw snapshot bytes, and wrong-key rejection without key hex leak. Physical-device at-rest verification remains DEVICE. |
| SEC-F | Sensitive filenames, paths, tokens or secrets in first-party logs. | CLOSED (first-party static source scan) | First-party source uses minimal enum-only warning logging. Does not certify transitive third-party SDKs or runtime log capture. |
| SEC-G | Symlink boundary during backup export, archive extraction, verifier, and blob resolution. | CLOSED (unit/CI) / TOCTOU residual | Export `onEnter` no-follow (PR #80, `52ac0f2`), extract symlink rejection + `CREATE_NEW` (PR #87, `d2d3e71`), verifier `NOFOLLOW_LINKS` + `onEnter` (PR #92, `4860860`), and `VaultBlobFiles` internal/external/root symlink rejection (PR #94, `1036fe8`). Native open-time `O_NOFOLLOW` on source read remains a residual hardening item. |
| SEC-H | SAF persisted grant storage corruption and atomic update safety. | CLOSED (unit/CI) / DEVICE | Atomic replace + temp cleanup (PR #75, `ff938f3`) and fail-closed read/parse preservation (PR #76, `2fa36f7`) merged. Picker/reboot persistence remains DEVICE. |
| SEC-I | Vault blob write atomicity and temporary file cleanup. | CLOSED (unit/CI) | `AtomicFileMove` uses `fd.sync()` + `ATOMIC_MOVE` with `REPLACE_EXISTING` fallback and cleans `.tmp`/`.stage.tmp` on `Throwable`; `VaultBlobFiles` enforces containment and symlink rejection (PR #94, `1036fe8`). |
| SEC-J | Restore journal crash recovery, manifest format validation, and staging cleanup. | CLOSED (unit/CI) / DEVICE | PR #73 (`088ce5e`), PR #88 (`c8183d9`), PR #92 (`4860860`), and PR #96 (`3e17d48`) add extraction-time and verifier-time `4 KiB` `manifest.txt` bounds, `format_version=1` validation, verified `clear()`, durable `rolled_back` checkpointing for idempotent partial-rollback retry, and adversarial tests. Real power-loss recovery remains DEVICE. |
| SEC-K | Search access policy for SAF and privacy documentation consistency. | CLOSED (code/CI; DEVICE) | PR #110 (`049c6e0`) blocks new searches and clears visible results after All-Files Access revocation; persisted encrypted index metadata remains until explicit index deletion/full Vault wipe. SAF v1 is browsing-only; SAF URI indexing is not implemented. Physical permission/provider behavior remains DEVICE. |
| SEC-L | Full Vault wipe / key destruction and crash recovery. | CLOSED (code/CI; DEVICE) | PR #111 (`c7daa28`) adds durable/fsynced wipe intent, restore/backup/session exclusion, verified deletion of DB + SQLite sidecars, blobs, backup/restore staging, rollback/journal/security temp files, and Android Keystore KEK invalidation. Startup retries pending wipe before restore recovery; failures fail closed. Exported backups remain untouched. Physical power-loss/hardware Keystore verification is DEVICE; no forensic flash-erase claim. |
| SEC-M | Streaming decryption output contract. | CLOSED (contract documented) | PR #89 (`95873cd`) explicitly documents `decryptStream` partial-output behavior (legacy V1 `Cipher.update()` and chunked V2) and directs callers to unexposed/temporary sinks or `decryptFileVerified`. |
| B2 | `SessionBoundIndexStores` omitted 5 delegating overrides. | CLOSED (unit/CI) | PR #85 (`3d4a590`) delegates all 5 methods with lock, stale-session invalidation, and concurrent-lock tests. |
| B3/SET-001 | Settings cancellation swallowing, stuck busy flag, and wipe cleanup cancellation. | CLOSED (unit/CI) | PR #86 (`625be72`) rethrows cancellation, resets `isIndexBusy` in `finally`, preserves FB-002 `NonCancellable` exclusion purge, and adds `ensureActive()` checkpoints in `deleteEntireIndex()`. |

## Android platform and permissions

| ID | Finding / control | Status | Evidence / next action |
|---|---|---|---|
| A-01 | `MANAGE_EXTERNAL_STORAGE` declared for personal-use mode. | OPEN-OWNER | S-2 / OD-20 permit personal use; OD-21 Play declaration remains mandatory before public distribution. |
| A-02 | `android:allowBackup="false"`. | CLOSED (packaged APK CI) / DEVICE | Verified via `aapt2` in `.github/workflows/ci.yml` (PR #91, `a03cebb`; `main` run `51693502917`). OS-level behavior still DEVICE. |
| A-03 | Legacy and modern backup rules exclude root, file, database, shared preferences and external domains. | CLOSED (static) | XML inspected; actual OS backup/transfer behavior remains DEVICE. |
| A-04 | No app-level `INTERNET` or `ACCESS_NETWORK_STATE` permission in packaged APKs. | CLOSED (packaged APK CI) | Verified by `aapt2` against both `debug` and `release` APKs on every CI run (PR #91, `a03cebb`; `main` run `51693502917`). Runtime network capture remains DEVICE. |
| A-05 | Single exported launcher activity in release APK. | CLOSED (packaged APK CI) | Verified by `aapt2` on `release` APK (PR #91, `a03cebb`): only `com.theperfectfilemanager.MainActivity` and `androidx.profileinstaller.ProfileInstallReceiver` (guarded by `android.permission.DUMP`) are exported. Debug-only tooling activities remain excluded from release. |
| A-06 | `FLAG_SECURE` policy for Vault and browser surfaces containing unlocked Vault data. | DEVICE | Policy and UI synchronization wiring exist; physical screenshot, screen recording and Recents behavior not tested. |
| A-07 | SAF permission lifecycle, provider errors and reboot persistence. | DEVICE / TO-VERIFY | Persistence hardening merged via PRs #75/#76; real provider variance and reboot persistence remain DEVICE. |

## Dependencies, CI and governance

| ID | Finding / control | Status | Evidence / next action |
|---|---|---|---|
| I-01 | Dependency versions pinned in version catalog. | CLOSED (static) | Dynamic versions blocked in CI (`ci.yml`). |
| I-02 | `androidx.exifinterface` pinned at 1.0.0. | CLOSED (CI) | Upgraded to stable `1.4.2` with Robolectric `4.18.1` JPEG/PNG/malformed tests in PR #79 (`65e23e9`). |
| I-03 | Compose BOM age / compatibility (`2024.09.00`). | OPEN-CODE (assessed) | Upstream stable `2026.12.00` (requires Kotlin 2.2+ and `compileSdk 37.1` per Nov '26 notes) documented in `docs/security/TECHNICAL_ASSESSMENTS_SEC_B_AND_I_03.md`; defer bump to dedicated UI/device-verified PR. |
| I-04 | SQLCipher version mismatch between docs and version catalog. | CLOSED (docs) | Current docs (`RELEASE_READINESS.md`, `REQUIREMENTS.md`, `DATA_MAP.md`) reference `4.22.0` with CI evidence (`95873cd`, run `51687134533`); dated historical records (`PHASE_1_EVIDENCE.md`, `PLATFORM_VERIFICATION.md`, `ADR-0002`) preserve `4.6.1` with dated `4.22.0` addenda (`e448475`). |
| I-05 | CycloneDX SBOM scoping (`bom.json` previously included test/UTP host deps). | CLOSED (CI + OSV) | PR #97 (`11173a4`) configures `tasks.cyclonedxDirectBom` to `releaseRuntimeClasspath` (`434` → `174` components) and enforces shipped/forbidden group checks in `ci.yml`. Live OSV batch scan (`api.osv.dev`, 2026-12-25) against all `162` third-party Maven runtime deps in `bom.json` (`51697582214`) returned **0 advisories**. |
| CI-01 | GitHub Actions actions pinned to full commit SHAs. | CLOSED (static) | Verified in `ci.yml` and `codeql.yml`. |
| CI-02 | Debug/release CI signing uses ephemeral credentials. | CLOSED (CI) | Production signing key remains owner-controlled outside CI/repo. |
| CI-03 | Debug APK artifact workflow. | CLOSED (CI) | 7-day retention internal testing artifact; `VersionCatalogPolicyTest` (PR #93, `207516f`) verifies no `upload-artifact` step uploads `apk/release` and requires exact `apk/debug/*.apk` path. |
| CI-04 | CI reports artifact. | CLOSED (CI) | `if: always()` upload for lint/unit reports plus `instrumented-reports` (PR #101, `8f71084`). `main` `4d7b683` (`51836625807`): `362/362` JUnit tests passed from `90` JUnit XML files (`0` failures/`0` errors/`0` skipped); Lint `0` errors / `0` fatal, `19` warnings per variant (`38` records total; `18` distinct `(id,message)` / `19` distinct `(id,message,file,line)` signatures) across `28` Lint XML files; `5/5` emulator tests passed from `2` instrumented XML files (`0` failures/`0` errors/`0` skipped). |
| CI-05 | Advanced CodeQL workflow (`java-kotlin`). | CLOSED (CI) | Active on `main`, PRs, and weekly schedule (`9f76d9e`). |
| CI-06 | Default CodeQL disabled / single workflow. | CLOSED (prior audit evidence) | Confirm only intended CodeQL workflow remains active. |
| CI-07 | Repository ruleset (`protect-main`). | CLOSED (API verified) / Governance note | Active rules (`30206497`): `pull_request`, strict `required_status_checks`, `non_fast_forward`, `deletion`, `required_review_thread_resolution`, `dismiss_stale_reviews_on_push`. `required_approving_review_count` is `0` (acceptable for solo-owner repo; raise to `>= 1` once a second reviewer is added). |
| CI-08 | CodeQL alerts API accessibility. | OPEN-OWNER | Re-verified `2026-12-25`: token receives `HTTP 403` on `/code-scanning/alerts`; grant Code scanning read permission or verify `CODEQL-1` closed in GitHub Security UI. |
| CI-09 | Stale Dependabot PRs. | CLOSED (verified) | Zero open Dependabot PRs on `main` (`0fa9a31`). |
| CI-SBOM | CycloneDX SBOM generation, validation & upload. | CLOSED (CI) | PR #78 (`14fe9e0`) + PR #97 (`11173a4`): `releaseRuntimeClasspath` only (`174` components), JSON/XML validated, SHA-256 summary, 30-day upload (`if-no-files-found: error`). |
| GOV-01 | Previous open Draft PR queue (#72–#76, #78–#80, #85–#106). | CLOSED | All synced to `main`, CI/CodeQL verified green, review threads resolved, and squash-merged cleanly. |
| GOV-02 | PR #76 original red-run evidence absent. | CLOSED (noted) | Honestly recorded above; failure-injection coverage added on `2fa36f7`. |

## Privacy, backup and product claims

| ID | Finding / control | Status | Evidence / next action |
|---|---|---|---|
| P-01 | Offline/no-network claim. | CLOSED (source/SBOM/APK CI) / DEVICE | First-party source, scoped `releaseRuntimeClasspath` `cyclonedx-sbom` (`174` components, run `51697582214`), and `aapt2` packaged-APK check (PR #91, `a03cebb`; `main` run `51693502917`) show zero networking SDKs (`okhttp`/`retrofit`/`ktor`/`volley`) and zero `INTERNET`/`ACCESS_NETWORK_STATE` permissions. Physical-device runtime traffic capture remains DEVICE. |
| P-02 | Analytics/crash-reporting SDKs and data collection. | CLOSED (source/SBOM CI) / TO-VERIFY runtime | Scoped `releaseRuntimeClasspath` `bom.json` (`174` components: `Apache-2.0: 148`, `ML Kit ToS: 9`, `Android SDK License: 4`, plus 13 internal modules and `sqlcipher-android`) shows zero Firebase Analytics, Crashlytics, Sentry, Bugsnag, ads, `LGPL`, `GPL`, or `EPL` runtime libs. `datatransport`, `firebase-components`/`encoders*`, and `play-services-base`/`basement`/`tasks` are transitive via ML Kit only, with all merged components `exported=false`. Runtime initialization audit remains TO-VERIFY. |
| P-03 | Backup outer-container metadata may remain visible even when payload is encrypted. | CLOSED (docs) | Explicitly disclosed in both `docs/PRIVACY_POLICY_DRAFT.md` and `docs/THREAT_MODEL.md`. |
| P-04 | Backup destination is user-selected. | CLOSED (static) | Confirmed by current architecture; device SAF flow remains DEVICE. |
| P-05 | Privacy policy placeholders and contact details. | OPEN-OWNER | Human owner/legal review; personal-use deferral under OD-20/OD-22 does not authorize invented values. |
| P-06 | Drive backup is planned but excluded from v1. | CLOSED (docs) | Consistently stated in `README.md`, `docs/PERMISSIONS.md`, `docs/THREAT_MODEL.md`, `docs/RELEASE_READINESS.md`, and `docs/PRIVACY_POLICY_DRAFT.md`; OD-13/OD-14/OD-09 gate later work. |

## Feature verification

| ID | Feature | Status | Evidence / next action |
|---|---|---|---|
| F-01 | Vault setup, passphrase and biometric code paths. | CLOSED (unit/CI) / DEVICE | PR #104 (`1923277`) hardened preview close/supersede/cancel races under `previewStateLock`. Verify actual Keystore and BiometricPrompt hardware via `docs/PHYSICAL_DEVICE_TEST_CHECKLIST.md`. |
| F-02 | Auto-lock on background/ON_STOP. | CLOSED (code) / DEVICE | PR #39 evidence exists; verify real process lifecycle and configured idle timeout on device. |
| F-03 | Lockout after repeated failures. | CLOSED (code) / OPEN residual | Five-failure policy exists; file-based reset limitation is SEC-A. |
| F-04 | Encrypted backup snapshot and blob export. | EMULATOR-PASS (snapshot) / DEVICE | PR #106 (`0fa9a31`) fixed WAL `ATTACH` `IllegalStateException` via isolated non-WAL export after `PRAGMA wal_checkpoint(FULL)`; 5x repeat regression passes on API 34 `x86_64` emulator (`51805351203`). Verify real SAF storage & key handling on physical hardware. |
| F-05 | Restore verify-stage-swap-rollback. | CLOSED (unit/CI) / DEVICE | PRs #73 (`088ce5e`), #88 (`c8183d9`), #92 (`4860860`), and #96 (`3e17d48`) merged with green CI/CodeQL; real power-loss and device restore remain DEVICE. |
| F-06 | Browser SAF and direct all-files access. | DEVICE / TO-VERIFY | Static source reviewed; test provider variance, denied permission, removable storage and reboot. |
| F-07 | Internal storage and SD-card enumeration. | DEVICE | Physical removable media required. |
| F-08 | Latin and Devanagari OCR. | EMULATOR-PASS / DEVICE | `MlKitDeviceOcrTest` passes on API 34 `x86_64` emulator (`instrumented-reports`, PR #101 `51705122227`, `27.02s`) against 3 static fixtures (`english_sample.png`, `devanagari_sample.png`, `scanned_sample.pdf`). Real-document accuracy, latency, memory, and thermal validation remain DEVICE. |
| F-09 | Search UI behavior and result isolation. | CLOSED (unit/CI) / DEVICE | PR #98 (`bac079f`) immediately clears displayed `results`/`hasSearched` on index invalidation; concurrency & OD-12 tests pass. Physical Compose UI/TalkBack check remains DEVICE. |
| F-10 | Semantic search. | OPEN-OWNER | Owner-approved direction exists, but product wording and readiness claims remain gated by OD-12/OD-15 and model-license review. |
| F-11 | Settings: excluded folders, delete/index controls and privacy behavior. | CLOSED (unit/CI) / DEVICE | Audited `SettingsUiViewModel.kt` (cancellation rethrow, `finally` busy reset, `onIndexMutated()`, `Dispatchers.IO` prefs, PR #86 `625be72`). Physical device UI/UX check remains DEVICE. |
| F-12 | Google Drive integration. | OPEN-OWNER | Not part of v1; OD-09 written scope confirmation required before Phase 6. |
| F-13 | Scheduled cloud backup. | CLOSED (policy) | Disabled by OD-14; do not add in v1. |

## Documentation and legal gates

| ID | Finding | Status | Required action |
|---|---|---|---|
| D-01 | Duplicate/misleading OD-08 references. | CLOSED (docs) | `docs/PERMISSIONS.md` updated to cite `OD-09` / `OD-13` / `OD-14` instead of `OD-08` (Secrets). |
| D-02 | PERMISSIONS & README cross-reference inaccuracies (`OD-06`). | CLOSED (docs) | Updated to `OD-21` / `OD-11` (and `OD-22` for privacy legal text) instead of `OD-06` (Foreign Keys & Migrations). |
| D-03 | Semantic-search UI wording. | OPEN-OWNER | Owner must approve exact product wording. |
| D-04 | Embedding model license. | OPEN-OWNER | Human license verification before shipping/sharing S3. |
| D-05 | Privacy draft branding/placeholders. | PARTIAL (branding fixed) / OPEN-OWNER | Removed stale `"Trims"` working name in `PRIVACY_POLICY_DRAFT.md` and `THREAT_MODEL.md`; owner/legal supplies `[DATE]` and `[DEVELOPER NAME]`. |
| D-06 | Google Drive backup scope claims. | CLOSED (docs) | `THREAT_MODEL.md`, `RELEASE_READINESS.md`, `PERMISSIONS.md`, `README.md`, and `PRIVACY_POLICY_DRAFT.md` state Drive is excluded from v1. |
| D-07 | Debug APK ephemeral key tester note. | CLOSED (docs) | Recorded in `README.md` and `RELEASE_READINESS.md`. |
| D-08 | All-files permission optional/declinable. | CLOSED (docs) | Documented with SAF fallback and degraded search scope in `PERMISSIONS.md` and `README.md`. |
| LEG-01 | Repository LICENSE and binary-only Google SDK terms. | OPEN-OWNER | OD-07 is human/legal STOP; do not choose or add a license autonomously. |
| LEG-02 | Google Play all-files declaration. | OPEN-OWNER | OD-21 required before Play/public distribution. |
| LEG-03 | Privacy policy contact and public URL. | OPEN-OWNER | OD-22 deferred for personal use; obtain real values before sharing. |

## Device-only verification gate

The following must remain **NOT VERIFIED** until tested on representative physical Android hardware:

1. Android Keystore auth-bound keys, TEE/StrongBox backing and permanent invalidation recovery.
2. BiometricPrompt behavior with actual enrolled biometrics and device credential.
3. SQLCipher native `libsqlcipher.so` on-disk encryption and wrong-key rejection on physical hardware (`VaultSnapshotRoundTripTest` is `EMULATOR-PASS` only on API 34 `x86_64`).
4. Backup/restore success, tamper rejection, process death and power-loss recovery.
5. SAF picker, persisted URI grant survival across reboot, provider failures and removable SD cards.
6. `FLAG_SECURE` screenshot, recording and Recents-thumbnail behavior.
7. Latin/Devanagari OCR quality, PDF/image handling, cancellation and memory use on real documents (`MlKitDeviceOcrTest` is `EMULATOR-PASS` only on static fixtures).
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


## Latest main reconciliation (2026-12-26)

- Current `main`: `4d7b68311351836935e4a97b9be33b14a649fb68` (PR #108 merged).
- Android CI `51836625807` and CodeQL `51836625769`: completed / success.
- Artifact recount: `90` JUnit XML = `362` tests (`0` failures, `0` errors, `0` skipped); `2` instrumented XML = `5` emulator tests (`0` failures, `0` errors, `0` skipped); `28` Lint XML = `38` warning records, `18` distinct `(id,message)` signatures and `19` distinct `(id,message,file,line)` signatures.
- CodeQL `java/zipslip` remediation is present and workflow green, but alert closure remains `TO-VERIFY` until GitHub Security UI/API provides direct evidence. Do not treat workflow success as alert closure.
- Repository-scoped open-PR search returned zero open PRs at reconciliation time.
