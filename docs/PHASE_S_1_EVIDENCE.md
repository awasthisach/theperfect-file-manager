# Phase S1 Evidence — File Inventory & Metadata Index (No ML, No Network)

- **Status:** `SANDBOX-PASS` (Unit tests, static checks, Android Lint, and debug APK compilation passed in AI Studio sandbox; GitHub CI and physical-device storage/SD verification remain `NOT VERIFIED`)
- **Date Verified:** 2026-12-05 (sandbox UTC timestamps `2026-12-05T21:24:40Z`–`2026-12-05T21:27:01Z`)
- **Scope:** Phase S1 only — File inventory domain models, reserved SPI interfaces, Room schema v3 (`indexed_files` + `MIGRATION_2_3`), internal + fake-SD filesystem enumerator, incremental metadata indexer, and static no-network policy enforcement.
- **Explicitly Excluded from S1:** ML models, OCR extraction (S2), embeddings (S3), search UI copy (S4), `MANAGE_EXTERNAL_STORAGE` or any new manifest permissions (`AndroidManifest.xml` remains at 0 permissions), new dependencies in `gradle/libs.versions.toml`, and Phase 2 vault code (`OD-05` remains blocked).

## 1. Implementation Artifacts

- **Domain Models & Reserved SPIs (`:core-model`):**
  - `core-model/src/main/java/com/theperfect/core/model/search/FileInventoryModels.kt`
  - `core-model/src/main/java/com/theperfect/core/model/search/SearchPluginSpi.kt` (`CloudIndexProvider.enabledByDefault = false`)
- **Encrypted Database Schema v3 (`:core-data`):**
  - `core-data/src/main/java/com/theperfect/core/data/entity/IndexedFileEntity.kt`
  - `core-data/src/main/java/com/theperfect/core/data/dao/IndexedFileDao.kt`
  - `core-data/src/main/java/com/theperfect/core/data/repository/RoomFileInventoryStore.kt`
  - `core-data/src/main/java/com/theperfect/core/data/db/ThePerfectDatabase.kt` (`SCHEMA_VERSION = 3`)
  - `core-data/src/main/java/com/theperfect/core/data/db/DatabaseMigrations.kt` (`MIGRATION_2_3`)
  - `core-data/src/main/java/com/theperfect/core/data/db/EncryptedDatabaseFactory.kt` (`fileInventoryStore` on `EncryptedVaultSession`)
  - `core-data/schemas/com.theperfect.core.data.db.ThePerfectDatabase/3.json` (KSP-exported, `version = 3`, `identityHash = 73d643aaafbc186546ac387a4b82b7d7`)
- **Storage Enumeration (`:core-storage`):**
  - `core-storage/src/main/java/com/theperfect/core/storage/inventory/LocalFileInventoryEnumerator.kt` (internal + removable SD enumeration, unmounted-volume skip, symlink canonical-path escape guard, unconditional vault root & `the_perfect_vault.db*` exclusion, hidden/system directory skip, user excluded-folder skip, 50 MB size cap, supported image/PDF/document MIME classification)
- **Incremental Indexer & Static Guard (`:core-search`):**
  - `core-search/build.gradle.kts` (wired existing pinned `libs.kotlinx.coroutines.core` and `libs.kotlinx.coroutines.test`; zero additions to `gradle/libs.versions.toml`)
  - `core-search/src/main/java/com/theperfect/core/search/FileInventoryIndexer.kt` (incremental sync, defensive vault-root guard, SD-unmount-safe pruning, one-action `clearEntireIndex()`)
- **Unit & Static Policy Tests:**
  - `core-data/src/test/java/com/theperfect/core/data/DatabaseMigrationAndForeignKeyTest.kt` (`1 -> 2 -> 3` schema parity + `indexed_files` insert & delete-all on `sqlite-bundled-jvm`)
  - `core-storage/src/test/java/com/theperfect/core/storage/inventory/LocalFileInventoryEnumeratorTest.kt` (multi-volume internal + SD + unmounted SD + symlink-into-vault + hidden/system + excluded folder + 50 MB size cap)
  - `core-search/src/test/java/com/theperfect/core/search/FileInventoryIndexerTest.kt` (incremental sync + SD unmount preservation + delete-all + defensive vault rejection)
  - `core-search/src/test/java/com/theperfect/core/search/SearchModuleNoNetworkPolicyTest.kt` (fails build if `:core-search`, `:core-storage`, `:core-ocr`, or `:feature-search` imports/references network APIs)

## 2. Sandbox Verification Outputs

### 2.1 Fresh Unit Test Execution (`gradle testDebugUnitTest --rerun --console=plain`)

- **Command:** `gradle testDebugUnitTest --rerun --console=plain`
- **Exit Code:** `0`
- **Result:** `BUILD SUCCESSFUL in 32s` (`265 actionable tasks: 85 executed, 14 from cache, 166 up-to-date`)

### 2.2 Verbatim JUnit XML `<testsuite>` Summary (`19` suites, `34` tests, `0` skipped, `0` failures, `0` errors)

Command: `grep -H '<testsuite ' */build/test-results/testDebugUnitTest/TEST-*.xml | sort`

```text
app/build/test-results/testDebugUnitTest/TEST-com.theperfectfilemanager.ManifestSecurityPolicyTest.xml:<testsuite name="com.theperfectfilemanager.ManifestSecurityPolicyTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:52.983Z" hostname="localhost" time="0.194">
app/build/test-results/testDebugUnitTest/TEST-com.theperfectfilemanager.VersionCatalogPolicyTest.xml:<testsuite name="com.theperfectfilemanager.VersionCatalogPolicyTest" tests="3" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:53.181Z" hostname="localhost" time="1.605">
core-backup/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.backup.CoreBackupSkeletonTest.xml:<testsuite name="com.theperfect.core.backup.CoreBackupSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:48.274Z" hostname="localhost" time="0.011">
core-data/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest.xml:<testsuite name="com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest" tests="4" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:52.146Z" hostname="localhost" time="0.453">
core-data/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.data.EncryptedDatabasePolicyTest.xml:<testsuite name="com.theperfect.core.data.EncryptedDatabasePolicyTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:52.605Z" hostname="localhost" time="0.457">
core-drive/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.drive.CoreDriveSkeletonTest.xml:<testsuite name="com.theperfect.core.drive.CoreDriveSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:48.166Z" hostname="localhost" time="0.01">
core-model/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.model.CoreModelSkeletonTest.xml:<testsuite name="com.theperfect.core.model.CoreModelSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:40.166Z" hostname="localhost" time="0.014">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.CoreOcrSkeletonTest.xml:<testsuite name="com.theperfect.core.ocr.CoreOcrSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:40.289Z" hostname="localhost" time="0.061">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.CoreSearchSkeletonTest.xml:<testsuite name="com.theperfect.core.search.CoreSearchSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:52.351Z" hostname="localhost" time="0.011">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.FileInventoryIndexerTest.xml:<testsuite name="com.theperfect.core.search.FileInventoryIndexerTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:52.373Z" hostname="localhost" time="0.581">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.SearchModuleNoNetworkPolicyTest.xml:<testsuite name="com.theperfect.core.search.SearchModuleNoNetworkPolicyTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:52.957Z" hostname="localhost" time="0.044">
core-security/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.security.CoreSecuritySkeletonTest.xml:<testsuite name="com.theperfect.core.security.CoreSecuritySkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:40.364Z" hostname="localhost" time="0.014">
core-storage/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.storage.CoreStorageSkeletonTest.xml:<testsuite name="com.theperfect.core.storage.CoreStorageSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:44.961Z" hostname="localhost" time="0.009">
core-storage/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.storage.inventory.LocalFileInventoryEnumeratorTest.xml:<testsuite name="com.theperfect.core.storage.inventory.LocalFileInventoryEnumeratorTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:44.977Z" hostname="localhost" time="0.127">
core-testing/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.testing.CoreTestingSkeletonTest.xml:<testsuite name="com.theperfect.core.testing.CoreTestingSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:43.884Z" hostname="localhost" time="0.065">
feature-browser/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.browser.FeatureBrowserSkeletonTest.xml:<testsuite name="com.theperfect.feature.browser.FeatureBrowserSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:43.868Z" hostname="localhost" time="0.01">
feature-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.search.FeatureSearchSkeletonTest.xml:<testsuite name="com.theperfect.feature.search.FeatureSearchSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:50.668Z" hostname="localhost" time="0.013">
feature-settings/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.settings.FeatureSettingsSkeletonTest.xml:<testsuite name="com.theperfect.feature.settings.FeatureSettingsSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:53.752Z" hostname="localhost" time="0.02">
feature-vault/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.vault.FeatureVaultSkeletonTest.xml:<testsuite name="com.theperfect.feature.vault.FeatureVaultSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-05T21:24:54.993Z" hostname="localhost" time="0.011">
```

### 2.3 Android Lint (`gradle lintDebug --console=plain`)

- **Command:** `gradle lintDebug --console=plain`
- **Exit Code:** `0`
- **Result:** `BUILD SUCCESSFUL in 40s` (`527 actionable tasks: 197 executed, 330 up-to-date`)

### 2.4 Applet / Debug APK Compilation (`compile_applet`)

- **Tool:** `compile_applet`
- **Timestamp:** `2026-12-05T13:26:47-08:00` → `2026-12-05T13:27:01-08:00`
- **Result:** `Build succeeded - the applet is compiled`

## 3. Explicitly NOT VERIFIED (Cannot Be Claimed From Sandbox Alone)

1. **GitHub Actions CI & `./gradlew` execution:** Not run in sandbox; requires owner push to `origin/main` (including the pending `.github/workflows/ci.yml` ephemeral `keytool` keystore fix) and a green GitHub Actions run.
2. **Real Android OS storage, SAF, & physical SD card unmount/remount:** S1 tests ran on JVM temporary directories simulating internal + removable SD volumes; physical Android device & SD card verification is `NOT VERIFIED`.
3. **SQLCipher AES-256 on-disk encryption (`libsqlcipher.so`):** `:core-data` migration tests execute against unencrypted `sqlite-bundled-jvm`; real Android SQLCipher disk encryption remains `NOT VERIFIED`.
4. **S-3 model license & `OD-07` legal gate:** Still `NOT VERIFIED` / `PENDING-HUMAN-LEGAL`.
