# Phase S2 Evidence — On-Device ML Kit OCR (Latin + Devanagari, Bundled)

- **Status:** `SANDBOX-PASS` (Unit tests, fixture contract tests, Room v3→v4 migration tests, static policy checks, Android Lint, and debug APK compilation passed in AI Studio sandbox; real device ML Kit OCR inference, SQLCipher on-disk encryption, ML Kit legal terms, and GitHub CI remain **`NOT VERIFIED`**)
- **Date Verified:** 2026-12-06 UTC (sandbox timestamps `2026-12-06T06:35:02Z`–`2026-12-06T06:36:32Z`)
- **Scope:** Phase S2 only — Bundled ML Kit Text Recognition v2 (Latin + Devanagari, `OD-19`), image (JPEG/PNG/WebP) and scanned PDF page-to-bitmap OCR pipeline, Room schema v4 (`ocr_text_entries` + `MIGRATION_3_4` + KSP `4.json`), honest readiness states (`PENDING`, `READY`, `FAILED`, `NOT_SUPPORTED`), 50 MB size cap, unconditional vault exclusion, and zero network permissions/APIs.
- **Explicitly Excluded:** `MANAGE_EXTERNAL_STORAGE`, `INTERNET`, Play Services runtime-downloaded ML Kit models, cloud APIs, embeddings (S3), UI search copy (S4 / `OD-12`), and Phase 2 Vault (`OD-05` & `OD-09` remain pending owner written answers).

## 1. Files Created / Modified

- **Version Catalog & Module Build:**
  - `gradle/libs.versions.toml` (pinned bundled `com.google.mlkit:text-recognition:16.0.1` and `com.google.mlkit:text-recognition-devanagari:16.0.1`)
  - `core-ocr/build.gradle.kts` (wired bundled ML Kit Latin/Devanagari + coroutines)
  - `core-ocr/src/main/AndroidManifest.xml` (strips transitive `datatransport` `INTERNET` and `ACCESS_NETWORK_STATE` via `tools:node="remove"`; adds zero permissions)
- **Domain Models (`:core-model`):**
  - `core-model/src/main/java/com/theperfect/core/model/search/OcrModels.kt` (`OcrReadinessState`, `OcrScript`, `OcrTextRecord`, `OcrCoverageSummary`, `OcrTextStore`)
- **Encrypted Database Schema v4 (`:core-data`):**
  - `core-data/src/main/java/com/theperfect/core/data/entity/OcrTextEntity.kt` (`ocr_text_entries` with cascading FK to `indexed_files`)
  - `core-data/src/main/java/com/theperfect/core/data/dao/OcrTextDao.kt`
  - `core-data/src/main/java/com/theperfect/core/data/repository/RoomOcrTextStore.kt`
  - `core-data/src/main/java/com/theperfect/core/data/db/ThePerfectDatabase.kt` (`SCHEMA_VERSION = 4`)
  - `core-data/src/main/java/com/theperfect/core/data/db/DatabaseMigrations.kt` (`MIGRATION_3_4`)
  - `core-data/src/main/java/com/theperfect/core/data/db/EncryptedDatabaseFactory.kt` (exposed `ocrTextStore` on `EncryptedVaultSession`)
  - `core-data/schemas/com.theperfect.core.data.db.ThePerfectDatabase/4.json` (KSP-exported, `version = 4`, `identityHash = fe93456e1b446f658f64c8f43c48fc42`)
  - `core-data/src/test/java/com/theperfect/core/data/DatabaseMigrationAndForeignKeyTest.kt` (v1→v2→v3→v4 migration, data survival, FK orphan rejection & cascade delete)
- **Bundled On-Device OCR Engine & Pipeline (`:core-ocr`):**
  - `core-ocr/src/main/java/com/theperfect/core/ocr/OcrContracts.kt`
  - `core-ocr/src/main/java/com/theperfect/core/ocr/MlKitBundledTextRecognizer.kt`
  - `core-ocr/src/main/java/com/theperfect/core/ocr/AndroidOcrPageDecoder.kt`
  - `core-ocr/src/main/java/com/theperfect/core/ocr/OnDeviceOcrProcessor.kt`
- **Unit, Fixture, & Static Policy Tests (`:core-ocr`):**
  - `core-ocr/src/test/java/com/theperfect/core/ocr/OnDeviceOcrProcessorTest.kt`
  - `core-ocr/src/test/java/com/theperfect/core/ocr/OcrFixtureContractTest.kt`
  - `core-ocr/src/test/java/com/theperfect/core/ocr/BundledMlKitPolicyTest.kt`
  - `core-ocr/src/test/resources/ocr_fixtures/english_sample.expected.txt`
  - `core-ocr/src/test/resources/ocr_fixtures/devanagari_sample.expected.txt`
- **Governance & Platform Documentation:**
  - `docs/PLATFORM_VERIFICATION.md` (documented bundled ML Kit Latin & Devanagari terms as `NOT VERIFIED` / `PENDING-HUMAN-LEGAL`)
  - `docs/RELEASE_READINESS.md` (updated S2 row with explicit `NOT VERIFIED` device/legal boundaries)
  - `docs/PHASE_S_2_EVIDENCE.md` (this file)

## 2. Sandbox Verification Outputs

### 2.1 KSP Schema v4 Export & Merged Debug Manifest Permission Check

- **Command 1:** `gradle :core-data:kspDebugKotlin :app:processDebugMainManifest --console=plain`
  - **Exit Code:** `0` (`BUILD SUCCESSFUL in 1m 34s`)
  - **Exported Schema:** `core-data/schemas/com.theperfect.core.data.db.ThePerfectDatabase/4.json` (`version = 4`, `identityHash = fe93456e1b446f658f64c8f43c48fc42`)
- **Command 2:** `gradle :app:processDebugMainManifest --console=plain && grep -n "uses-permission" app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml`
  - **Exit Code:** `0` (`BUILD SUCCESSFUL in 4s`)
  - **Merged Manifest `uses-permission` Output (verbatim):**
```text
15:    <uses-permission android:name="com.theperfectfilemanager.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />
```
  - Confirms zero `INTERNET`, zero `ACCESS_NETWORK_STATE`, and zero `MANAGE_EXTERNAL_STORAGE` in the merged debug APK manifest.

### 2.2 Fresh Unit Test Execution (`gradle testDebugUnitTest --rerun --console=plain`)

- **Command:** `gradle testDebugUnitTest --rerun --console=plain && grep -H '<testsuite ' */build/test-results/testDebugUnitTest/TEST-*.xml | sort`
- **Exit Code:** `0`
- **Result:** `BUILD SUCCESSFUL in 26s` (`267 actionable tasks: 79 executed, 14 from cache, 174 up-to-date`)
- **JUnit XML Totals:** **22 suites, 43 tests, 0 skipped, 0 failures, 0 errors**

```text
app/build/test-results/testDebugUnitTest/TEST-com.theperfectfilemanager.ManifestSecurityPolicyTest.xml:<testsuite name="com.theperfectfilemanager.ManifestSecurityPolicyTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:04.238Z" hostname="localhost" time="0.269">
app/build/test-results/testDebugUnitTest/TEST-com.theperfectfilemanager.VersionCatalogPolicyTest.xml:<testsuite name="com.theperfectfilemanager.VersionCatalogPolicyTest" tests="3" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:04.512Z" hostname="localhost" time="2.319">
core-backup/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.backup.CoreBackupSkeletonTest.xml:<testsuite name="com.theperfect.core.backup.CoreBackupSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:02.022Z" hostname="localhost" time="0.016">
core-data/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest.xml:<testsuite name="com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest" tests="4" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:02.224Z" hostname="localhost" time="0.311">
core-data/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.data.EncryptedDatabasePolicyTest.xml:<testsuite name="com.theperfect.core.data.EncryptedDatabasePolicyTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:02.541Z" hostname="localhost" time="0.297">
core-drive/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.drive.CoreDriveSkeletonTest.xml:<testsuite name="com.theperfect.core.drive.CoreDriveSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:02.110Z" hostname="localhost" time="0.016">
core-model/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.model.CoreModelSkeletonTest.xml:<testsuite name="com.theperfect.core.model.CoreModelSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:05.842Z" hostname="localhost" time="0.012">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.BundledMlKitPolicyTest.xml:<testsuite name="com.theperfect.core.ocr.BundledMlKitPolicyTest" tests="3" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:10.523Z" hostname="localhost" time="0.285">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.CoreOcrSkeletonTest.xml:<testsuite name="com.theperfect.core.ocr.CoreOcrSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:10.812Z" hostname="localhost" time="0.001">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.OcrFixtureContractTest.xml:<testsuite name="com.theperfect.core.ocr.OcrFixtureContractTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:10.820Z" hostname="localhost" time="1.288">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.OnDeviceOcrProcessorTest.xml:<testsuite name="com.theperfect.core.ocr.OnDeviceOcrProcessorTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:12.111Z" hostname="localhost" time="0.034">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.CoreSearchSkeletonTest.xml:<testsuite name="com.theperfect.core.search.CoreSearchSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:07.428Z" hostname="localhost" time="0.009">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.FileInventoryIndexerTest.xml:<testsuite name="com.theperfect.core.search.FileInventoryIndexerTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:07.444Z" hostname="localhost" time="0.563">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.SearchModuleNoNetworkPolicyTest.xml:<testsuite name="com.theperfect.core.search.SearchModuleNoNetworkPolicyTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:08.010Z" hostname="localhost" time="0.031">
core-security/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.security.CoreSecuritySkeletonTest.xml:<testsuite name="com.theperfect.core.security.CoreSecuritySkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:08.554Z" hostname="localhost" time="0.051">
core-storage/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.storage.CoreStorageSkeletonTest.xml:<testsuite name="com.theperfect.core.storage.CoreStorageSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:10.729Z" hostname="localhost" time="0.011">
core-storage/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.storage.inventory.LocalFileInventoryEnumeratorTest.xml:<testsuite name="com.theperfect.core.storage.inventory.LocalFileInventoryEnumeratorTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:10.751Z" hostname="localhost" time="0.272">
core-testing/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.testing.CoreTestingSkeletonTest.xml:<testsuite name="com.theperfect.core.testing.CoreTestingSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:10.904Z" hostname="localhost" time="0.012">
feature-browser/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.browser.FeatureBrowserSkeletonTest.xml:<testsuite name="com.theperfect.feature.browser.FeatureBrowserSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:11.144Z" hostname="localhost" time="0.062">
feature-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.search.FeatureSearchSkeletonTest.xml:<testsuite name="com.theperfect.feature.search.FeatureSearchSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:13.948Z" hostname="localhost" time="0.067">
feature-settings/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.settings.FeatureSettingsSkeletonTest.xml:<testsuite name="com.theperfect.feature.settings.FeatureSettingsSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:13.928Z" hostname="localhost" time="0.01">
feature-vault/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.vault.FeatureVaultSkeletonTest.xml:<testsuite name="com.theperfect.feature.vault.FeatureVaultSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T06:35:13.939Z" hostname="localhost" time="0.009">
```

### 2.3 Android Lint (`gradle lintDebug --console=plain`)

- **Command:** `gradle lintDebug --console=plain`
- **Exit Code:** `0`
- **Result:** `BUILD SUCCESSFUL in 1m` (`529 actionable tasks: 181 executed, 348 up-to-date`)

### 2.4 Debug APK Compilation (`compile_applet`)

- **Tool:** `compile_applet`
- **Timestamp:** `2026-12-05T22:35:30-08:00` → `2026-12-05T22:36:16-08:00`
- **Result:** `Build succeeded - the applet is compiled`

## 3. Explicitly NOT VERIFIED (Honesty Boundary)

1. **Real ML Kit Native OCR Inference (`DEVICE-ONLY`):** `MlKitBundledTextRecognizer` (Latin & Devanagari native models) and `AndroidOcrPageDecoder` (`BitmapFactory` + `PdfRenderer`) were compiled, linted, and contract-tested via fakes/fixtures on JVM, but **real ML Kit text extraction accuracy and offline airplane-mode execution on English & Devanagari images and scanned PDFs remain `NOT VERIFIED` until run on a real Android phone.**
2. **GitHub Actions CI (`./gradlew`):** Not run in sandbox; requires owner push from AI Studio to `origin/main` and verification of the resulting GitHub Actions run.
3. **SQLCipher AES-256 On-Disk Encryption (`libsqlcipher.so`):** Room v1→v4 migration and FK cascade tests ran on unencrypted `sqlite-bundled-jvm`; real Android SQLCipher encryption remains `NOT VERIFIED`.
4. **ML Kit Legal Terms (`OD-07`):** Documented in `docs/PLATFORM_VERIFICATION.md` with status **`NOT VERIFIED` (`PENDING-HUMAN-LEGAL`)**; no legal decision was made.
