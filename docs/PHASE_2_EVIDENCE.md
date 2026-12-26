# Phase 2 Evidence — Key Management & Encrypted Vault (`:core-security`, `:feature-vault`)

- **Status:** `SANDBOX-PASS` (**NOT `VERIFIED`** — Android Keystore TEE/StrongBox hardware execution, `BiometricPrompt` UI/CryptoObject authentication, SQLCipher on-disk encryption, and GitHub CI remain **`NOT VERIFIED`**)
- **Date Verified:** 2026-12-06 UTC (sandbox timestamps `2026-12-06T07:37:05Z`–`2026-12-06T07:39:40Z`)
- **Scope:** Phase 2 per owner-approved `OD-05` delegated defaults (`docs/VAULT_RECOVERY_POLICY.md`):
  - Auth-bound Android Keystore KEK (`setUserAuthenticationRequired(true)`, `setInvalidatedByBiometricEnrollment(true)`, per-use CryptoObject authentication, explicit `KeyPermanentlyInvalidatedException` handling)
  - Strong Passphrase KDF wrapper (`PassphrasePolicy` rejecting 4–6 digit and all digits-only PINs, minimum 12 chars + variety; `PBKDF2WithHmacSHA256` default 600,000 iterations + AES-256-GCM; wipes caller `CharArray` and derived key buffers)
  - RFC 5869 HKDF-SHA256 domain-separated subkey derivation (SQLCipher DB key vs. AEAD file-blob key)
  - Authenticated AES-256-GCM `VaultBlobCipher` with `blobId` AAD binding and atomic verified file decryption (zero partial plaintext output on tampering)
  - Restart-persistent exponential `PersistedVaultLockoutController` (5 failures → 30s..30m bounded cap, backward clock-rollback defense, `autoWipeEnabled = false`)
  - Domain-level `VaultSessionController` (`StateFlow<VaultState>`, explicit lock, inactivity auto-lock, immediate DB session close + in-memory key handle wiping, domain lock guard throwing `VaultLockedException`)
  - Manual composition root wiring in `AppGraph.kt` (`OD-02`, zero Hilt, zero new dependencies in `gradle/libs.versions.toml`, zero new manifest permissions)

## 1. Files Created / Modified

- **Domain Security Models (`:core-model`):**
  - `core-model/src/main/java/com/theperfect/core/model/security/VaultSecurityModels.kt`
- **Cryptographic Core & Lockout (`:core-security`):**
  - `core-security/build.gradle.kts` (wired existing pinned `kotlinx-coroutines-core` & `kotlinx-coroutines-test`)
  - `core-security/src/main/java/com/theperfect/core/security/PassphrasePolicy.kt`
  - `core-security/src/main/java/com/theperfect/core/security/AndroidKeystoreKekProvider.kt`
  - `core-security/src/main/java/com/theperfect/core/security/VaultBlobCipher.kt`
  - `core-security/src/main/java/com/theperfect/core/security/VaultLockoutController.kt`
  - `core-security/src/main/java/com/theperfect/core/security/VaultKeyManager.kt`
- **Vault Lifecycle Controller (`:feature-vault`):**
  - `feature-vault/build.gradle.kts` (wired existing pinned `kotlinx-coroutines-core` & `kotlinx-coroutines-test`)
  - `feature-vault/src/main/java/com/theperfect/feature/vault/VaultSessionController.kt`
- **Manual Composition Root (`:app`):**
  - `app/src/main/java/com/theperfectfilemanager/AppGraph.kt`
- **Security Control Regression Tests:**
  - `core-security/src/test/java/com/theperfect/core/security/PassphrasePolicyAndWrapperTest.kt`
  - `core-security/src/test/java/com/theperfect/core/security/PersistedVaultLockoutControllerTest.kt`
  - `core-security/src/test/java/com/theperfect/core/security/VaultBlobCipherAndSubkeyTest.kt`
  - `core-security/src/test/java/com/theperfect/core/security/VaultKeyManagerAndPolicyTest.kt`
  - `feature-vault/src/test/java/com/theperfect/feature/vault/VaultSessionControllerTest.kt`
- **Governance & Evidence Docs:**
  - `docs/OWNER_DECISIONS.md`
  - `docs/VAULT_RECOVERY_POLICY.md`
  - `docs/REQUIREMENTS.md`
  - `docs/RELEASE_READINESS.md`
  - `docs/PHASE_2_EVIDENCE.md` (this file)

## 2. Sandbox Verification Outputs (`SANDBOX-PASS`)

### 2.1 Fresh Unit & Static Security Control Tests (`gradle testDebugUnitTest --rerun --console=plain`)

- **Command:** `gradle testDebugUnitTest --rerun --console=plain && grep -H '<testsuite ' */build/test-results/testDebugUnitTest/TEST-*.xml | sort`
- **Exit Code:** `0`
- **JUnit XML Totals:** **27 suites, 53 tests, 0 skipped, 0 failures, 0 errors**

```text
app/build/test-results/testDebugUnitTest/TEST-com.theperfectfilemanager.ManifestSecurityPolicyTest.xml:<testsuite name="com.theperfectfilemanager.ManifestSecurityPolicyTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:21.907Z" hostname="localhost" time="0.1">
app/build/test-results/testDebugUnitTest/TEST-com.theperfectfilemanager.VersionCatalogPolicyTest.xml:<testsuite name="com.theperfectfilemanager.VersionCatalogPolicyTest" tests="3" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:22.010Z" hostname="localhost" time="1.496">
core-backup/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.backup.CoreBackupSkeletonTest.xml:<testsuite name="com.theperfect.core.backup.CoreBackupSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:14.748Z" hostname="localhost" time="0.06">
core-data/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest.xml:<testsuite name="com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest" tests="4" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:15.161Z" hostname="localhost" time="0.545">
core-data/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.data.EncryptedDatabasePolicyTest.xml:<testsuite name="com.theperfect.core.data.EncryptedDatabasePolicyTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:15.711Z" hostname="localhost" time="0.439">
core-drive/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.drive.CoreDriveSkeletonTest.xml:<testsuite name="com.theperfect.core.drive.CoreDriveSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:16.919Z" hostname="localhost" time="0.011">
core-model/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.model.CoreModelSkeletonTest.xml:<testsuite name="com.theperfect.core.model.CoreModelSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:05.847Z" hostname="localhost" time="0.069">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.BundledMlKitPolicyTest.xml:<testsuite name="com.theperfect.core.ocr.BundledMlKitPolicyTest" tests="3" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:06.953Z" hostname="localhost" time="0.202">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.CoreOcrSkeletonTest.xml:<testsuite name="com.theperfect.core.ocr.CoreOcrSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:07.159Z" hostname="localhost" time="0.0">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.OcrFixtureContractTest.xml:<testsuite name="com.theperfect.core.ocr.OcrFixtureContractTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:07.164Z" hostname="localhost" time="0.743">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.OnDeviceOcrProcessorTest.xml:<testsuite name="com.theperfect.core.ocr.OnDeviceOcrProcessorTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:07.912Z" hostname="localhost" time="0.102">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.CoreSearchSkeletonTest.xml:<testsuite name="com.theperfect.core.search.CoreSearchSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:18.116Z" hostname="localhost" time="0.012">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.FileInventoryIndexerTest.xml:<testsuite name="com.theperfect.core.search.FileInventoryIndexerTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:18.142Z" hostname="localhost" time="0.768">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.SearchModuleNoNetworkPolicyTest.xml:<testsuite name="com.theperfect.core.search.SearchModuleNoNetworkPolicyTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:18.913Z" hostname="localhost" time="0.091">
core-security/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.security.CoreSecuritySkeletonTest.xml:<testsuite name="com.theperfect.core.security.CoreSecuritySkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:18.237Z" hostname="localhost" time="0.009">
core-security/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.security.PassphrasePolicyAndWrapperTest.xml:<testsuite name="com.theperfect.core.security.PassphrasePolicyAndWrapperTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:18.309Z" hostname="localhost" time="0.703">
core-security/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.security.PersistedVaultLockoutControllerTest.xml:<testsuite name="com.theperfect.core.security.PersistedVaultLockoutControllerTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:19.019Z" hostname="localhost" time="0.122">
core-security/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.security.VaultBlobCipherAndSubkeyTest.xml:<testsuite name="com.theperfect.core.security.VaultBlobCipherAndSubkeyTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:19.145Z" hostname="localhost" time="0.067">
core-security/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.security.VaultKeyManagerAndPolicyTest.xml:<testsuite name="com.theperfect.core.security.VaultKeyManagerAndPolicyTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:19.215Z" hostname="localhost" time="0.489">
core-storage/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.storage.CoreStorageSkeletonTest.xml:<testsuite name="com.theperfect.core.storage.CoreStorageSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:06.016Z" hostname="localhost" time="0.019">
core-storage/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.storage.inventory.LocalFileInventoryEnumeratorTest.xml:<testsuite name="com.theperfect.core.storage.inventory.LocalFileInventoryEnumeratorTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:06.050Z" hostname="localhost" time="0.274">
core-testing/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.testing.CoreTestingSkeletonTest.xml:<testsuite name="com.theperfect.core.testing.CoreTestingSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:08.751Z" hostname="localhost" time="0.062">
feature-browser/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.browser.FeatureBrowserSkeletonTest.xml:<testsuite name="com.theperfect.feature.browser.FeatureBrowserSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:08.975Z" hostname="localhost" time="0.01">
feature-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.search.FeatureSearchSkeletonTest.xml:<testsuite name="com.theperfect.feature.search.FeatureSearchSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:19.616Z" hostname="localhost" time="0.01">
feature-settings/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.settings.FeatureSettingsSkeletonTest.xml:<testsuite name="com.theperfect.feature.settings.FeatureSettingsSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:21.346Z" hostname="localhost" time="0.01">
feature-vault/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.vault.FeatureVaultSkeletonTest.xml:<testsuite name="com.theperfect.feature.vault.FeatureVaultSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:22.554Z" hostname="localhost" time="0.011">
feature-vault/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.vault.VaultSessionControllerTest.xml:<testsuite name="com.theperfect.feature.vault.VaultSessionControllerTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:37:22.577Z" hostname="localhost" time="0.33">
```

### 2.2 Android Lint & Merged Debug Manifest Permission Check

- **Command:** `gradle lintDebug --console=plain && grep -n "uses-permission" app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml`
- **Exit Code:** `0`
- **Result:** `BUILD SUCCESSFUL in 1m 16s` (`533 actionable tasks: 149 executed, 384 up-to-date`)
- **Merged Manifest `uses-permission` Output (verbatim):**
```text
15:    <uses-permission android:name="com.theperfectfilemanager.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />
```

### 2.3 Debug APK Compilation (`compile_applet`)

- **Tool:** `compile_applet`
- **Timestamp:** `2026-12-05T23:38:11-08:00` → `2026-12-05T23:39:40-08:00`
- **Result:** `Build succeeded - the applet is compiled`

## 3. Explicitly NOT VERIFIED (Honesty Boundary)

1. **Android Keystore Hardware / TEE / StrongBox Execution:** `AndroidKeystoreKekProvider` (`setUserAuthenticationRequired(true)`, `KeyPermanentlyInvalidatedException`, `BiometricPrompt.CryptoObject`) was verified by compilation, Android Lint, and static policy tests + JVM fakes, but **real Android Keystore TEE/StrongBox execution and `BiometricPrompt` authentication remain `NOT VERIFIED` until run on a physical Android phone.**
2. **SQLCipher AES-256 On-Disk Encryption (`libsqlcipher.so`):** Remains **`NOT VERIFIED`** on Android hardware.
3. **GitHub Actions CI (`./gradlew`):** Not run in sandbox; requires owner push from AI Studio to `origin/main` and verification of the resulting GitHub Actions run.
4. **Flash / JVM Zeroization:** In-memory `Arrays.fill` wiping is best-effort only; guaranteed hardware flash or JVM GC zeroization is **never claimed**.
5. **Unchanged Pending Decisions:** `OD-07` (`LICENSE` + binary SDKs), `OD-09` (Drive scope for Phase 6), `OD-12`/`OD-15` wording, and `S-3` model license remain untouched / `PENDING`.

## SEC-L follow-up (2026-12-26; PR #111)

Full Vault wipe is now implemented and CI-verified beyond the original Phase 2 evidence:

- Durable, atomic, fsynced wipe-intent marker; parent-directory fsync after data-path deletion and before clearing the intent.
- Exclusive coordination with restore journal/staging/swap, backup export staging/flush, and the Vault session lifecycle; concurrent unlock/setup is blocked.
- Verified cleanup of the encrypted database, SQLite sidecars, Vault blobs, local backup/restore staging, restore rollback/journal siblings, atomic metadata temp files, key envelope and lockout state; Android Keystore KEK invalidation is verified by the key manager.
- Startup replays pending wipe before restore recovery. Partial failure retains the marker and keeps the Vault fail-closed.
- JVM regression tests cover successful wipe, failed deletion, startup retry, symlink-safe deletion, marker/data-directory fsync failures, and concurrent unlock exclusion.

**Boundary:** exported backup files outside app-private storage remain untouched. This is application-level deletion/key invalidation, not forensic flash sanitization. Physical process-kill/power-loss behavior and hardware Keystore behavior remain `NOT VERIFIED` pending device testing.
