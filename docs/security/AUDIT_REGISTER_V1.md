# Security & Release Audit Register v1.0

**Repository:** `awasthisach/theperfect-file-manager`  
**Register baseline:** `main` at `b42771a2ce54d6b65341d4fe999c3b04d0f0440d`  
**Prepared:** 2026-12-23  
**Scope:** Consolidated engineering register from prior audit evidence and targeted source review. This is not a penetration test, legal approval, or device certification.

## Status definitions

- **CLOSED** — evidence supports closure on the audited baseline.
- **OPEN-CODE** — source change or additional code-level test/review remains.
- **OPEN-DOC** — documentation correction remains.
- **OPEN-OWNER** — owner/legal decision required; do not decide autonomously.
- **DEVICE** — requires physical Android hardware or representative device execution.
- **TO-VERIFY** — evidence is incomplete; do not infer absence or safety.

## Current change-set context

The following fixes exist on separate open Draft PRs and are **not part of the baseline main SHA**. They must not be marked CLOSED until merged and the resulting main commit is re-audited.

| PR | Change | CI | Register treatment |
|---|---|---|---|
| #72 | FolderDao replace/upsert cascade data-loss correction | Green | OPEN pending independent review and merge |
| #73 | Vault restore journal crash-recovery correction | Green | OPEN pending independent review and merge |
| #74 | VaultUiViewModel exception/cancellation handling | Green | OPEN pending independent review and merge |
| #75 | SAF grant-store atomic replacement | Green | OPEN pending independent review and merge |
| #76 | SAF grant-store read/parse failure preservation | Green | Green at head `e7a31a298b6c9e2049c5535daf9a8776372dfc50`; OPEN pending independent review and merge |

**Test-evidence caveat:** PR #76's regression test was committed before implementation, but the expected failing CI result was not captured. Do not describe it as proven red-to-green evidence. Apply the same evidence discipline to any other PR without a preserved failing run.

## Security and storage

| ID | Finding / control | Status | Evidence / next action |
|---|---|---|---|
| SEC-A | File-based lockout counter is resettable by clearing app data; app restart alone does not reset it. | OPEN-OWNER | Residual limitation documented under OD-05; evaluate Keystore-bound counter as a separately scoped enhancement. |
| SEC-B | PBKDF2 600k is not memory-hard. | OPEN-CODE | Documented trade-off; assess Argon2id migration separately with compatibility and recovery plan. |
| SEC-C | Broad `Throwable` catches may swallow cancellation or fatal conditions. | OPEN-CODE | PR #74 narrows selected VaultUiViewModel catches, but full-repository catch audit and merge remain outstanding. |
| SEC-D | Plaintext temporary files/cache artifacts across OCR, preview and restore paths. | TO-VERIFY | Source trace: restore/export staging contains SQLCipher snapshots, encrypted blobs and wrapped key envelopes; OCR renders pages in memory; preview decrypts in memory and wipes its byte array. `decryptFileVerified()` creates a plaintext sibling `.stage.tmp`, but no production call site was found in the audited source tree; process-death cleanup for any future caller is not guaranteed. Keep this gate open until that lifecycle is hardened or the API is constrained. |
| SEC-E | OCR extracted text persistence and at-rest protection. | TO-VERIFY | OCR text is stored in Room; SQLCipher factory wiring exists, but on-disk encryption and wrong-key rejection require native-device verification. |
| SEC-F | Sensitive filenames, paths, tokens or secrets in first-party logs. | CLOSED (first-party static source scan) | All 103 production Kotlin/Java source files in the baseline tree were scanned. The only logging call found is `Log.w` in `UnknownEnumFallback`, whose message contains only enum type and field name—not the raw value, filename, path, token or key. This does not certify logging behavior inside transitive third-party SDKs or runtime log capture. |
| SEC-G | Direct filesystem canonicalization and symlink race. | OPEN-CODE | Canonical paths are used for exclusion; TOCTOU remains between canonicalization and later filesystem access. Add symlink-escape tests and assess descriptor-based/no-follow access where supported. |
| SEC-H | SAF persisted grant storage corruption and atomic update safety. | OPEN pending PRs #75/#76 | Baseline behavior was unsafe on read/replace failure. Re-audit after both PRs merge; picker and reboot persistence remain DEVICE. |
| SEC-I | Vault blob write atomicity and temporary file cleanup. | TO-VERIFY | Atomic staging/rename implementation exists; complete failure-injection and crash cleanup review remains. |
| SEC-J | Restore journal crash recovery and staging cleanup. | OPEN pending PR #73 | PR #73 is green but unmerged; verify crash injection and retained recovery artifacts after merge. |
| SEC-K | Search access policy for SAF and privacy documentation consistency. | OPEN-OWNER | SEC-007 scope/wording requires owner decision; do not infer policy. |
| SEC-L | Vault wipe / key destruction semantics. | OPEN-OWNER | M-1 follow-up and threat-model scope require explicit owner decision. |
| SEC-M | Streaming decryption output contract. | OPEN-CODE | `decryptStream` is not an all-or-nothing output API: legacy V1 uses `Cipher.update()` and can emit plaintext before the final AEAD tag is checked; V2 authenticates each chunk before writing it, but earlier chunks remain in output if a later chunk fails. Current verifier writes to a discard/digest stream; `decryptBytes` keeps output in an internal buffer that is not returned on failure; `decryptFileVerified` stages plaintext and commits only after full success. Document the contract and prevent direct writes to final plaintext destinations. |

## Android platform and permissions

| ID | Finding / control | Status | Evidence / next action |
|---|---|---|---|
| A-01 | `MANAGE_EXTERNAL_STORAGE` declared for personal-use mode. | OPEN-OWNER | S-2 / OD-20 permit personal use; OD-21 Play declaration remains mandatory before public distribution. |
| A-02 | `android:allowBackup="false"`. | CLOSED (static) | Present in app manifest. OS-level behavior still DEVICE. |
| A-03 | Legacy and modern backup rules exclude root, file, database, shared preferences and external domains. | CLOSED (static) | XML inspected; actual OS backup/transfer behavior remains DEVICE. |
| A-04 | No app-level INTERNET permission in app manifest. | TO-VERIFY | App manifest inspected; OCR library manifest explicitly removes inherited network permissions per platform documentation. Re-check merged manifest and all variants before asserting offline guarantee. |
| A-05 | Single exported launcher activity. | CLOSED (static) | Manifest shows exported MainActivity with MAIN/LAUNCHER intent filter; re-check merged manifest for variants. |
| A-06 | `FLAG_SECURE` policy for Vault and browser surfaces containing unlocked Vault data. | DEVICE | Policy and UI synchronization wiring exist; physical screenshot, screen recording and Recents behavior not tested. |
| A-07 | SAF permission lifecycle, provider errors and reboot persistence. | DEVICE / TO-VERIFY | Source handles persistable read grants; provider query failures and device-specific providers require testing. PRs #75/#76 pending merge. |

## Dependencies, CI and governance

| ID | Finding / control | Status | Evidence / next action |
|---|---|---|---|
| I-01 | Dependency versions pinned in version catalog. | CLOSED (static) | Re-check on dependency changes. |
| I-02 | `androidx.exifinterface` pinned at 1.0.0. | OPEN-CODE | Review supported stable upgrade, API compatibility and tests; this is a maintenance finding, not a confirmed CVE. |
| I-03 | Compose BOM age / compatibility. | OPEN-CODE | Review against current Compose dependencies before changing; avoid opportunistic mass upgrades. |
| I-04 | SQLCipher version mismatch between docs and version catalog. | OPEN-DOC | Align docs with actual pinned dependency after confirming current catalog. |
| I-05 | Gradle/deprecation warnings and future build compatibility. | TO-VERIFY | Capture current CI warning output and classify actionable warnings. |
| CI-01 | GitHub Actions actions pinned to full commit SHAs. | CLOSED (prior audit evidence) | Revalidate workflows when changed. |
| CI-02 | Debug signing uses ephemeral/non-production credentials. | CLOSED (prior audit evidence) | Ensure no production signing secrets are exposed. |
| CI-03 | Debug APK artifact workflow. | CLOSED (prior audit evidence) | Keep test policy and artifact policy aligned. |
| CI-04 | CI reports artifact. | CLOSED (prior audit evidence) | Verify artifact retention and contents when workflow changes. |
| CI-05 | Advanced CodeQL workflow. | OPEN-CODE | PR #71 / workflow state must be rechecked against current main and CI. |
| CI-06 | Default CodeQL disabled. | CLOSED (prior audit evidence) | Confirm only one intended CodeQL workflow is active. |
| CI-07 | Repository ruleset and required CI checks. | CLOSED (prior API evidence; revalidate) | Required Android CI checks were configured; approval count was zero. Owner may choose stronger review requirement. |
| CI-08 | CodeQL manual-trigger vs PR-trigger discrepancy. | TO-VERIFY | Inspect workflow triggers and repository security configuration together. |
| CI-09 | Stale Dependabot PRs. | OPEN-CODE | Review, close or update each stale dependency PR; do not bulk-merge. |
| GOV-01 | PRs #72–#76 are Draft and unmerged. | OPEN | Keep unmerged until independent review, conflict check, and final CI on latest head. |
| GOV-02 | PR #76 test-first red evidence absent. | OPEN-DOC / evidence gap | Correct PR narrative or add a reproducible failing test run in a separate controlled workflow; do not fabricate historical evidence. |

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
