# The Perfect File Manager — Repository Audit Report

**Repository:** https://github.com/awasthisach/theperfect-file-manager  
**Audit date:** 22 December 2026  
**Audited branch:** `main`  
**Audited commit:** `f450159fbd213c868a4a7b800a86c1dc2e71f31b`  
**Report status:** Static source and CI evidence review; not a full penetration test or device certification.

---

## 1. Executive summary

The repository contains a meaningful privacy/security architecture, including Android Keystore integration, passphrase-based key wrapping, encrypted Vault storage, encrypted blob handling, and a CI workflow. However, the audit identified issues that should be addressed before treating the current state as release-ready.

The highest-priority findings are:

1. **Restore rollback can fail silently while the app reports that the old Vault was restored.**
2. **No durable startup recovery mechanism was identified for a restore interrupted by process death or device shutdown.**
3. **ZIP extraction has no visible limits for total extracted size, per-entry size, or entry count.**
4. **Backup verification checks the database and counts blob files, but does not appear to authenticate every blob before restore.**
5. **The current CI run fails because a test's APK-upload policy contradicts the workflow's debug APK artifact upload.**

Other issues include stale documentation, unclear permission-policy precedence, and a privacy-policy statement that overstates the encryption applied to the backup container.

**Recommendation:** Prioritize restore correctness and crash recovery before UI enhancements or additional features. Do not call the current commit release-ready while the latest verified CI run is failing and the restore recovery concerns remain unresolved.

## 2. Scope, evidence and limitations

### 2.1 Evidence inspected

The review used GitHub repository/API data and source files at the commit listed above. It examined:

- Repository identity, default branch and commit SHA
- Recursive repository tree
- Android manifest and permission declarations
- Vault key management and passphrase policy
- Backup archive creation and extraction
- Backup verification and restore/swap flow
- Blob encryption implementation
- Search/storage architecture at a static source level
- CI workflow and GitHub Actions job logs
- Selected security, privacy and owner-decision documents
- Dependency version catalog

### 2.2 Tool and execution status

| Tool or activity | Status |
|---|---|
| GitHub integration | Available; read-only repository inspection performed |
| Plugin-management skill | Loaded and read |
| Dedicated security-scanner plugin | Searched; no suitable dedicated scanner identified |
| Repository tree | Retrieved; 513 entries, not truncated |
| Local Git clone | Failed due to DNS/network error |
| Local Android build/tests | Not run |
| GitHub Actions | Workflow and logs inspected |
| Physical Android device | Not tested |

No repository files were modified, no commit was created, and no write operation was performed against `main`.

### 2.3 Important limitations

This report is not a full line-by-line review of all 513 repository entries. It is a source- and CI-evidence-based report of findings substantiated during this review.

The following remain **NOT VERIFIED**:

- Dependency CVE scan
- Complete secret-scanning result
- Full local Android build
- Full accessibility and localization parity
- Physical-device security behavior
- Rooted-device and process-compromise testing
- TEE/StrongBox-backed Keystore behavior
- Real-device BiometricPrompt behavior
- SQLCipher on-disk encryption and wrong-key rejection on physical hardware
- Physical SD-card enumeration
- OCR accuracy on representative physical devices

Static source presence or an emulator test does not prove physical-hardware security.

## 3. Repository identity and CI status

### 3.1 Repository identity

- Repository: `awasthisach/theperfect-file-manager`
- Branch: `main`
- Audited HEAD: `f450159fbd213c868a4a7b800a86c1dc2e71f31b`
- Commit date shown by GitHub: 21 December 2026

This is newer than earlier SHAs discussed in previous reviews. Older reports should not be treated as describing this exact HEAD.

### 3.2 CI evidence

- [GitHub Actions Run #217](https://github.com/awasthisach/theperfect-file-manager/actions/runs/50865986248) failed.
- [GitHub Actions Run #218](https://github.com/awasthisach/theperfect-file-manager/actions/runs/50869479667) also had a failed unit-test job for the audited HEAD.
- Run #218's emulator instrumented smoke job passed.
- The unit-test failure caused later Lint, APK build, release APK build and SBOM stages to be skipped.

The reported failing test was:

`VersionCatalogPolicyTest.staticCheck_ciWorkflow_runsAssembleReleaseWithoutUploadingApk`

The test failure is not a harmless warning. It means the workflow did not complete the intended verification chain.

### 3.3 Main branch protection

The GitHub API inspection returned:

- `protected: false` for `main`
- No enforced required status checks
- An empty repository rulesets result

Therefore, the repository configuration did not provide evidence that green CI is enforced before changes reach `main`.

**Recommendation:** Configure branch protection or repository rules so that required CI checks must pass before merging or updating `main`.

---

# 4. Findings

## F-01 — Restore rollback can fail silently while reporting success-like recovery

**Severity:** High — P1  
**Area:** Vault restore reliability and data safety  
**Evidence:** [VaultRestoreService.kt, lines 154–160](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/feature-vault/src/main/java/com/theperfect/feature/vault/VaultRestoreService.kt#L154-L160)

Relevant code:

```kotlin
if (!liveOk) {
  runCatching { outcome.revert() }
  clearStagingLocked()
  onRestoreStateChanged()
  return@synchronized VaultRestoreOutcome.FailedRolledBack(
    "नए vault की जाँच विफल; पुराना vault वापस लगा दिया गया है।",
  )
}
```

### Problem

`outcome.revert()` can fail. The `runCatching` wrapper suppresses that failure, but the method still returns `FailedRolledBack` and tells the user that the old Vault has been restored.

This creates a mismatch between the actual filesystem state and the message presented to the user.

Possible sequence:

1. New Vault installation or verification fails.
2. Rollback is attempted.
3. Rollback itself fails.
4. The failure is suppressed.
5. Staging is cleared.
6. The caller is told that the old Vault was restored.

### Impact

- The old Vault may not have been restored.
- Recovery files may be lost or become inaccessible.
- The user may trust an inaccurate recovery message.
- The app may enter a state where the Vault is unavailable or internally inconsistent.

### Required correction

- Check and preserve the rollback result.
- Do not return `FailedRolledBack` unless rollback is positively confirmed.
- Add a distinct `RecoveryRequired` or equivalent failure state.
- Do not delete staging or backup files when rollback has not been confirmed.
- Surface an actionable recovery-required state to the UI.

### Required tests

Add tests for:

- New Vault verification failure + successful rollback.
- New Vault verification failure + failed rollback.
- Rollback failure must not return `FailedRolledBack`.
- Recovery files must not be deleted when rollback is uncertain.

Related source: [VaultRestoreSwap.kt, lines 62–69](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/feature-vault/src/main/java/com/theperfect/feature/vault/VaultRestoreSwap.kt#L62-L69)

## F-02 — No durable recovery evidence for restore interrupted by process death

**Severity:** High — P1  
**Area:** Vault restore crash consistency  
**Evidence:** [VaultRestoreSwap.kt, lines 32–55](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/feature-vault/src/main/java/com/theperfect/feature/vault/VaultRestoreSwap.kt#L32-L55)

### Problem

The restore swap process renames existing files to `.restore-bak` and installs replacement files in multiple steps.

Normal exceptions may trigger rollback. But Android process termination, device crash, or power loss can occur without executing a `catch` block.

A separate startup recovery implementation for `.restore-bak` files was not identified in the inspected source tree.

### Potential impact

If the process stops partway through a restore:

- The live database may be absent under its expected name.
- The database and key envelope may represent different versions.
- Blob storage and database contents may be inconsistent.
- Backup files may remain without automatic recovery.
- The app may fail to open a Vault that could otherwise be recovered.

### Required correction

Implement a durable restore journal:

1. Write a restore journal before replacing live files.
2. Record each completed replacement step.
3. Verify the complete new Vault before marking the restore committed.
4. On every startup, inspect any incomplete restore journal.
5. Recover deterministically to a known-good old or new state.
6. Delete journal and backup files only after recovery/commit is confirmed.

### Required tests

- Simulate process termination after each swap step.
- Restart the recovery component.
- Verify the resulting Vault is either the complete old state or the complete new state.
- Verify no mixed database/envelope/blob state is accepted.
- Verify cleanup does not delete the only recoverable copy.

**Note:** Existing ordinary rollback unit tests do not, by themselves, prove crash recovery.

## F-03 — ZIP extraction has no visible resource limits

**Severity:** Medium–High — P2  
**Area:** Backup import and denial-of-service resilience  
**Evidence:** [VaultBackupArchive.kt, lines 38–55](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/core-backup/src/main/java/com/theperfect/core/backup/VaultBackupArchive.kt#L38-L55)

Relevant code:

```kotlin
while (entry != null) {
  if (!entry.isDirectory) {
    require(isSafeName(entry.name))
    val dest = File(targetDir, entry.name)
    dest.parentFile?.mkdirs()
    dest.outputStream().use { zip.copyTo(it) }
    extracted.add(dest)
  }
  zip.closeEntry()
  entry = zip.nextEntry
}
```

### Positive observation

The code calls `isSafeName(entry.name)`, which is intended to prevent unsafe archive paths. This is a useful safeguard.

### Problem

The inspected extraction loop does not visibly enforce:

- Maximum total uncompressed bytes
- Maximum size per entry
- Maximum number of entries
- Duplicate entry-name rejection
- Maximum directory nesting depth

A crafted archive can consume excessive disk space or create an excessive number of files.

### Impact

- Staging/cache storage can fill.
- Restore may fail partway through.
- App availability may be affected.
- Resource exhaustion may occur before the restore validation stage.

### Required correction

Add:

- Total extracted-byte limit
- Per-entry byte limit
- Entry-count limit
- Duplicate normalized-path rejection
- Directory-depth limit where appropriate
- Streaming counters while copying
- Immediate abort and staging cleanup on limit violation

### Required tests

- ZIP bomb / excessive expansion
- Single oversized entry
- Too many entries
- Duplicate entry names
- Duplicate paths after normalization
- Path traversal attempts
- Limit exceeded partway through extraction

## F-04 — Backup verification does not appear to authenticate every blob

**Severity:** Medium — P2  
**Area:** Backup integrity and restore validation  
**Evidence:** [VaultBackupVerifier.kt, lines 22–44](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/feature-vault/src/main/java/com/theperfect/feature/vault/VaultBackupVerifier.kt#L22-L44)

The verifier:

1. Extracts the archive.
2. Locates the database snapshot and key envelope.
3. Opens the database key using the passphrase.
4. Calls `snapshotPasses()` to validate the database.
5. Counts files in the blob directory.

Relevant code:

```kotlin
val blobCount = blobsDir.walkTopDown().count { it.isFile }
```

### Problem

Counting blob files is not equivalent to verifying their cryptographic integrity.

`VaultBlobCipher` implements authenticated decryption, but the inspected backup-verification flow does not show every blob being decrypted/authenticated before restore is accepted.

### Impact

A backup could contain a corrupt or tampered blob while database verification succeeds. The user may only discover the problem later when opening that file.

### Required correction

- Read expected blob IDs and paths from the database.
- Verify every expected blob exists.
- Authenticate each blob using its AEAD mechanism.
- Reject missing, duplicate, unexpected or malformed blobs according to an explicit policy.
- Complete verification before replacing the live Vault.
- Use bounded-memory streaming for large blobs.

### Required tests

- Tampered blob authentication failure
- Missing blob
- Unexpected blob
- Duplicate blob/path
- Truncated blob
- Valid large blob under bounded-memory verification

Related source: [VaultBlobCipher.kt](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/core-security/src/main/java/com/theperfect/core/security/VaultBlobCipher.kt)

## F-05 — CI workflow and test policy contradict each other

**Severity:** High — P1  
**Area:** CI correctness and release gate  
**Evidence:** [CI workflow](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/.github/workflows/ci.yml); [VersionCatalogPolicyTest.kt, lines 161–173](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71b/app/src/test/java/com/theperfectfilemanager/VersionCatalogPolicyTest.kt#L161-L173)

The workflow contains a debug APK artifact upload step:

- Step: `Upload debug APK (internal testing, 7 days)`
- Artifact path: `app/build/outputs/apk/debug/*.apk`

The policy test asserts that `.github/workflows/ci.yml` must not contain `.apk`:

```kotlin
assertFalse(
  ".github/workflows/ci.yml must not upload APK files as CI artifacts",
  yaml.contains(".apk", ignoreCase = true),
)
```

### Problem

The workflow allows debug APK artifact upload, while the test rejects APK references in the workflow.

### CI evidence

- [Run #217](https://github.com/awasthisach/theperfect-file-manager/actions/runs/50865986248) failed.
- [Run #218](https://github.com/awasthisach/theperfect-file-manager/actions/runs/50869479667) also had a failed unit-test job for the audited HEAD.
- The failing test was reported as `VersionCatalogPolicyTest.staticCheck_ciWorkflow_runsAssembleReleaseWithoutUploadingApk`.
- Run #218's emulator instrumented smoke job passed.
- The unit-test failure caused later Lint, debug APK build, release APK build and SBOM stages to be skipped.

### Required owner decision

Choose one policy:

**Option A — Keep debug APK artifact upload for internal testing.** Then update the policy test so it specifically prohibits release APK upload while allowing the intended debug artifact.

**Option B — Prohibit APK artifacts entirely.** Then remove the debug APK upload step from the workflow and keep the policy test aligned with that decision.

Do not simply weaken the test without deciding the intended release/artifact policy.

## F-06 — Data Map contains stale dependency versions and stale implementation status

**Severity:** Medium — P2  
**Area:** Documentation accuracy  
**Evidence:** [DATA_MAP.md, lines 7–11](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/docs/DATA_MAP.md#L7-L11); [Version Catalog](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/gradle/libs.versions.toml)

The Data Map lists:

| Dependency | Data Map | Current Version Catalog |
|---|---:|---:|
| AndroidX Biometric | 1.1.0 | 1.4.0 |
| SQLCipher Android | 4.6.1 | 4.22.0 |

The Data Map also marks phases 2–7 as not yet implemented, while the current source tree contains implementations for Vault authentication, encrypted backup/restore, OCR and search.

### Impact

- Reviewers may rely on stale dependency information.
- Security and privacy documentation may describe features inaccurately.
- Release-readiness decisions may be based on obsolete phase status.

### Required correction

- Reconcile Data Map against current source.
- Derive dependency versions from the version catalog.
- Separate implemented, planned and NOT VERIFIED states.
- Add a documentation parity check where practical.

## F-07 — Privacy Policy overstates backup-container encryption

**Severity:** Medium — P2  
**Area:** Privacy and security claims  
**Evidence:** [PRIVACY_POLICY_DRAFT.md, lines 33–38](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/docs/PRIVACY_POLICY_DRAFT.md#L33-L38); [VaultBackupArchive.kt, lines 13–16](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/core-backup/src/main/java/com/theperfect/core/backup/VaultBackupArchive.kt#L13-L16)

The privacy-policy draft says the backup file is encrypted with the backup passphrase.

The archive implementation describes a plain ZIP container containing separately protected payloads such as encrypted database data, encrypted blobs and a passphrase-wrapped key envelope.

### Distinction

- Database payload: encrypted.
- Blob payloads: encrypted.
- Key envelope: passphrase-protected.
- ZIP container itself: not shown as an encrypted archive format.
- ZIP metadata, including entry names and manifest information, may remain visible.

### Required correction

State precisely that sensitive payloads inside the archive are encrypted individually, rather than claiming the entire ZIP container is encrypted.

## F-08 — Owner decisions contain conflicting storage-permission policy statements

**Severity:** Medium — P2  
**Area:** Product policy and Android permission compliance  
**Evidence:** [OWNER_DECISIONS.md, lines 15 and 30–32](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/docs/OWNER_DECISIONS.md#L15-L32); [AndroidManifest.xml](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4b800a86c1dc2e71f31b/app/src/main/AndroidManifest.xml)

`OD-04` says to use SAF/MediaStore only and not use `MANAGE_EXTERNAL_STORAGE`.

A later statement, `S-2`, says `MANAGE_EXTERNAL_STORAGE` is owner-approved for personal use.

The current manifest declares the permission.

### Interpretation

`S-2` may be intended as a later exception to `OD-04`, but the document does not clearly mark `OD-04` as superseded or amended.

### Required correction

- Explicitly state that `S-2` is an exception to `OD-04` for personal use.
- Define a separate policy gate for public distribution/Play publishing.
- Keep manifest, permission documentation and owner decisions aligned.

This is an owner policy decision. It should not be silently changed by an automated code fix.

## F-09 — Biometric design document is stale relative to current implementation

**Severity:** Medium — P2  
**Area:** Security documentation  
**Evidence:** [VAULT_UNLOCK_BIOMETRIC_DESIGN.md](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/docs/VAULT_UNLOCK_BIOMETRIC_DESIGN.md)

The document still describes itself as a design note and says biometric unlock is not wired into the UI.

The current source tree contains:

- `AndroidBiometricAuthGateway.kt`
- `VaultUiViewModel.kt`
- `VaultSessionController.kt`
- `VaultKeyManager.kt`

The repository also contains `VaultBiometricUnlockTest`.

The README describes biometric implementation as merged while physical-hardware verification remains pending.

### Required correction

Update the document to describe the implemented flow, current API-level behavior, fallback behavior and remaining device-verification requirements.

Do not change hardware verification status from NOT VERIFIED unless actual device evidence is recorded.

---

# 5. Positive findings

The audit also found several security decisions and implementation elements that are directionally sound.

| Area | Observed implementation |
|---|---|
| Android backup | `allowBackup=false` |
| Network permission | No `INTERNET` permission in the inspected manifest |
| Key management | Android Keystore and wrapped DEK architecture |
| Passphrase KDF | PBKDF2-HMAC-SHA256, 600,000 iterations |
| Blob encryption | AES-256-GCM |
| Blob streaming | v1 and v2 format reader |
| Blob integrity | AEAD authentication implementation exists |
| Database encryption | Separate SQLCipher database-key derivation |
| Storage | SAF and direct-browser implementations are separated |
| Search | Explicit Vault-exclusion policy exists |
| CI actions | Workflow actions are pinned to full commit SHAs |
| CI permissions | `contents: read` |

Relevant sources:

- [VaultBlobCipher.kt](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/core-security/src/main/java/com/theperfect/core/security/VaultBlobCipher.kt)
- [PassphrasePolicy.kt](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/core-security/src/main/java/com/theperfect/core/security/PassphrasePolicy.kt)
- [EncryptedDatabaseFactory.kt](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/core-data/src/main/java/com/theperfect/core/data/db/EncryptedDatabaseFactory.kt)

These source-level observations do not certify hardware-backed security.

# 6. Verification coverage matrix

| Audit area | Status |
|---|---|
| Repository identity and current SHA | VERIFIED |
| Repository tree | VERIFIED |
| Manifest and permissions | STATIC REVIEW |
| Vault key management | STATIC REVIEW |
| Passphrase policy | STATIC REVIEW |
| Blob encryption/streaming | STATIC REVIEW |
| Backup archive | STATIC REVIEW |
| Restore and rollback | STATIC REVIEW |
| Search architecture | STATIC REVIEW |
| CI workflow and failure | CI LOG VERIFIED |
| Documentation contradictions | STATIC REVIEW |
| Dependency CVE scan | NOT VERIFIED |
| Complete secret-scanning result | NOT VERIFIED |
| Full local Android build | NOT VERIFIED |
| Full accessibility checks | NOT VERIFIED |
| Full localization parity | NOT VERIFIED |
| Physical-device security | NOT VERIFIED |
| Rooted-device/process-compromise testing | NOT VERIFIED |

# 7. Recommended remediation order

Use one change per item/commit. Do not start the next item until the previous one has passing tests and green CI.

| Order | Work item | Required evidence before/after fix |
|---:|---|---|
| 1 | F-01: rollback failure handling | Failing rollback test, then passing test |
| 2 | F-02: crash recovery journal | Process-kill recovery test |
| 3 | F-03: ZIP extraction limits | ZIP bomb, duplicate and oversized-entry tests |
| 4 | F-04: blob integrity verification | Tampered/missing blob tests |
| 5 | F-05: CI policy contradiction | Explicit owner policy and passing CI test |
| 6 | F-06 to F-09: documentation corrections | Source-to-document parity evidence |
| 7 | Branch protection | Required CI checks enforced on `main` |
| 8 | Dependency/security scan | Scan report tied to exact commit SHA |

## 7.1 Change discipline

For each item:

1. Verify branch and exact HEAD before editing.
2. Inspect working-tree status; do not overwrite existing changes.
3. Add a failing test first.
4. Record the failing test output.
5. Implement only the scoped fix.
6. Run the relevant test suite.
7. Run full required CI.
8. Record commit SHA and CI run URL.
9. Do not proceed until the required checks pass.

Do not mark device-dependent items as verified based on unit tests or emulator-only results.

# 8. Final assessment

The repository has a credible security-oriented architecture and several useful safeguards. However, the restore rollback and crash-recovery areas need stronger guarantees before users should rely on them for important Vault data.

The current commit should **not** be described as a verified release candidate because:

- The latest inspected unit-test job failed.
- Later CI stages were skipped.
- Restore rollback can suppress a rollback failure while reporting recovery.
- Durable recovery after process death was not established by the inspected evidence.
- Backup extraction and blob-integrity verification need stronger validation.
- Several security and privacy documents are stale or contradictory.
- Physical-device security remains unverified.

## Immediate priority

Start with **F-01: rollback failure handling**, using a narrowly scoped failing-test-first change. Then address F-02 crash recovery. Avoid combining these with UI, branding or unrelated feature work.

**No fixes were applied as part of this audit report.**

---

## Source links

- [Repository](https://github.com/awasthisach/theperfect-file-manager)
- [Audited commit](https://github.com/awasthisach/theperfect-file-manager/commit/f450159fbd213c868a4a7b800a86c1dc2e71f31b)
- [CI Run #217](https://github.com/awasthisach/theperfect-file-manager/actions/runs/50865986248)
- [CI Run #218](https://github.com/awasthisach/theperfect-file-manager/actions/runs/50869479667)
- [VaultRestoreService.kt](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/feature-vault/src/main/java/com/theperfect/feature/vault/VaultRestoreService.kt)
- [VaultRestoreSwap.kt](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/feature-vault/src/main/java/com/theperfect/feature/vault/VaultRestoreSwap.kt)
- [VaultBackupArchive.kt](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/core-backup/src/main/java/com/theperfect/core/backup/VaultBackupArchive.kt)
- [VaultBackupVerifier.kt](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/feature-vault/src/main/java/com/theperfect/feature/vault/VaultBackupVerifier.kt)
- [VersionCatalogPolicyTest.kt](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/app/src/test/java/com/theperfectfilemanager/VersionCatalogPolicyTest.kt)
- [DATA_MAP.md](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/docs/DATA_MAP.md)
- [PRIVACY_POLICY_DRAFT.md](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/docs/PRIVACY_POLICY_DRAFT.md)
- [OWNER_DECISIONS.md](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/docs/OWNER_DECISIONS.md)
- [VAULT_UNLOCK_BIOMETRIC_DESIGN.md](https://github.com/awasthisach/theperfect-file-manager/blob/f450159fbd213c868a4a7b800a86c1dc2e71f31b/docs/VAULT_UNLOCK_BIOMETRIC_DESIGN.md)
