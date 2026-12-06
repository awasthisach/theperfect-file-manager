# Phase S2 Evidence — On-Device ML Kit OCR (Latin + Devanagari, Bundled)

- **Status:** `SANDBOX-PASS` (**NOT `VERIFIED`** — real ML Kit OCR accuracy on English/Devanagari images and scanned PDFs, SQLCipher on-disk encryption, ML Kit legal terms, and GitHub CI remain **`NOT VERIFIED`**)
- **Date Updated:** 2026-12-06 UTC (sandbox timestamps `2026-12-06T07:01:04Z`–`2026-12-06T07:04:20Z`)
- **Scope:** Phase S2 + S2 Fixture & Device-Test Hardening — Bundled ML Kit Text Recognition v2 (Latin + Devanagari, `OD-19`), image (JPEG/PNG/WebP) and scanned PDF page-to-bitmap OCR pipeline, Room schema v4 (`ocr_text_entries` + `MIGRATION_3_4` + KSP `4.json`), honest readiness states (`PENDING`, `READY`, `FAILED`, `NOT_SUPPORTED`), 50 MB size cap, unconditional vault exclusion, committed binary OCR fixtures (< 100 KB total), and device-only `androidTest` (`MlKitDeviceOcrTest`).
- **Explicitly Excluded:** `MANAGE_EXTERNAL_STORAGE`, `INTERNET`, Play Services runtime-downloaded ML Kit models, cloud APIs, Espresso, embeddings (S3), UI search copy (S4 / `OD-12`), and Phase 2 Vault (`OD-05` & `OD-09` remain pending owner written answers).

## 1. Committed OCR Test Fixtures & Provenance (Total Binary Size: 31,872 bytes / ~31.1 KB < 100 KB)

All fixtures are **100% synthetic, self-authored in the sandbox, and contain zero personal or real-person data**:

| Fixture File | Size (Bytes) | Known Ground Truth (`.expected.txt`) | Synthetic Generation Source |
|---|---:|---|---|
| `core-ocr/src/test/resources/ocr_fixtures/english_sample.png` | `10,260` | `INVOICE TOTAL 4200` / `DATE 2026-12-06` (`english_sample.expected.txt`) | Rendered in sandbox (640×210 RGB PNG) using OpenJDK 21 `java.awt.Graphics2D` + `TextLayout` with system `/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf`. Visually inspected. |
| `core-ocr/src/test/resources/ocr_fixtures/devanagari_sample.png` | `11,098` | `रसीद संख्या 108` / `कुल राशि 4200` (`devanagari_sample.expected.txt`) | Rendered in sandbox (640×210 RGB PNG) using OpenJDK 21 `java.awt.Graphics2D` + `TextLayout` with temporary Google Fonts `Noto Sans Devanagari` TTF (OFL-1.1, downloaded to `/tmp`, not committed). Visually inspected for proper Devanagari matra/conjunct shaping. |
| `core-ocr/src/test/resources/ocr_fixtures/scanned_sample.pdf` | `10,514` | `SCANNED RECEIPT 2026` / `ORDER ID 9042` (`scanned_sample.expected.txt`) | Synthetic 1-page image-only PDF 1.4 (`/Subtype /Image`, FlateDecode RGB, zero PDF text operators) rendered via OpenJDK 21 `Graphics2D` + `DejaVuSans.ttf` and packaged using Python 3 stdlib `zlib`. Visually inspected. |

Shared into `:core-ocr`'s `androidTest` APK without duplicating binary files via `sourceSets["androidTest"].assets.srcDir("src/test/resources")`.

## 2. Test Execution Boundary: JVM vs. Device-Only (`androidTest`)

| Test Class | Source Set | Where It Runs | Sandbox Status | What It Proves / Does NOT Prove |
|---|---|---|---|---|
| `OnDeviceOcrProcessorTest` (5 tests) | `core-ocr/src/test` | JVM (`testDebugUnitTest`) | `SANDBOX-PASS` | Fake recognizer contract: `PENDING→READY`, `PENDING→FAILED`, `NOT_SUPPORTED`, 50 MB size cap, vault/symlink exclusion, cooperative cancellation, script merging, coverage summary. |
| `OcrFixtureContractTest` (2 tests) | `core-ocr/src/test` | JVM (`testDebugUnitTest`) | `SANDBOX-PASS` | Verifies committed `english_sample.png`, `devanagari_sample.png`, and `scanned_sample.pdf` exist, total < 100 KB, have valid PNG/PDF-1.4 structure and rendered text pixels, and pass through `OnDeviceOcrProcessor` via fake recognizers. **Does NOT execute real ML Kit.** |
| `BundledMlKitPolicyTest` (3 tests) | `core-ocr/src/test` | JVM (`testDebugUnitTest`) | `SANDBOX-PASS` | Static policy check: bundled ML Kit artifacts only (no `play-services-mlkit` / runtime download), `core-ocr` manifest strips `INTERNET` & `ACCESS_NETWORK_STATE`, zero forbidden APIs. |
| `DatabaseMigrationAndForeignKeyTest` (4 tests) | `core-data/src/test` | JVM (`testDebugUnitTest`) | `SANDBOX-PASS` | Real SQLite (`sqlite-bundled-jvm`, unencrypted) `v1→v2→v3→v4` migration, exact schema parity with KSP `4.json`, data preservation, FK orphan rejection & cascade delete. |
| `SearchModuleNoNetworkPolicyTest`, `ManifestSecurityPolicyTest`, `VersionCatalogPolicyTest` | `core-search`, `app` | JVM (`testDebugUnitTest`) | `SANDBOX-PASS` | Zero network APIs in search/storage/ocr modules, zero manifest permissions in `:app`, pinned version catalog with zero unused aliases. |
| **`MlKitDeviceOcrTest`** (1 test) | **`core-ocr/src/androidTest`** | **Real Android Device (`connectedDebugAndroidTest`)** | **COMPILED ONLY (`NOT VERIFIED`)** | Runs **real** bundled `MlKitBundledTextRecognizer.latin()`, `MlKitBundledTextRecognizer.devanagari()`, and `AndroidOcrPageDecoder` (`BitmapFactory` + `PdfRenderer`) on `english_sample.png`, `devanagari_sample.png`, and `scanned_sample.pdf`. **Cannot run on JVM; execution & OCR accuracy remain `NOT VERIFIED` until run on a real phone.** |

## 3. Sandbox Verification Outputs (`SANDBOX-PASS`)

### 3.1 Fresh JVM Unit Tests & Device Test Compilation

- **Command:** `gradle testDebugUnitTest :core-ocr:compileDebugAndroidTestKotlin --rerun --console=plain && grep -H '<testsuite ' */build/test-results/testDebugUnitTest/TEST-*.xml | sort`
- **Exit Code:** `0`
- **Result:** `BUILD SUCCESSFUL in 1m 39s` (`273 actionable tasks: 190 executed, 83 from cache`)
- **JUnit XML Totals (JVM `testDebugUnitTest`):** **22 suites, 44 tests, 0 skipped, 0 failures, 0 errors**

```text
app/build/test-results/testDebugUnitTest/TEST-com.theperfectfilemanager.ManifestSecurityPolicyTest.xml:<testsuite name="com.theperfectfilemanager.ManifestSecurityPolicyTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:34.777Z" hostname="localhost" time="0.116">
app/build/test-results/testDebugUnitTest/TEST-com.theperfectfilemanager.VersionCatalogPolicyTest.xml:<testsuite name="com.theperfectfilemanager.VersionCatalogPolicyTest" tests="3" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:34.897Z" hostname="localhost" time="1.142">
core-backup/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.backup.CoreBackupSkeletonTest.xml:<testsuite name="com.theperfect.core.backup.CoreBackupSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:25.026Z" hostname="localhost" time="0.012">
core-data/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest.xml:<testsuite name="com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest" tests="4" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:28.726Z" hostname="localhost" time="0.603">
core-data/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.data.EncryptedDatabasePolicyTest.xml:<testsuite name="com.theperfect.core.data.EncryptedDatabasePolicyTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:29.334Z" hostname="localhost" time="0.405">
core-drive/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.drive.CoreDriveSkeletonTest.xml:<testsuite name="com.theperfect.core.drive.CoreDriveSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:25.016Z" hostname="localhost" time="0.012">
core-model/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.model.CoreModelSkeletonTest.xml:<testsuite name="com.theperfect.core.model.CoreModelSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:04.640Z" hostname="localhost" time="0.065">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.BundledMlKitPolicyTest.xml:<testsuite name="com.theperfect.core.ocr.BundledMlKitPolicyTest" tests="3" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:16.435Z" hostname="localhost" time="0.143">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.CoreOcrSkeletonTest.xml:<testsuite name="com.theperfect.core.ocr.CoreOcrSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:16.581Z" hostname="localhost" time="0.0">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.OcrFixtureContractTest.xml:<testsuite name="com.theperfect.core.ocr.OcrFixtureContractTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:16.608Z" hostname="localhost" time="0.363">
core-ocr/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.ocr.OnDeviceOcrProcessorTest.xml:<testsuite name="com.theperfect.core.ocr.OnDeviceOcrProcessorTest" tests="5" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:17.003Z" hostname="localhost" time="0.037">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.CoreSearchSkeletonTest.xml:<testsuite name="com.theperfect.core.search.CoreSearchSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:29.429Z" hostname="localhost" time="0.008">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.FileInventoryIndexerTest.xml:<testsuite name="com.theperfect.core.search.FileInventoryIndexerTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:29.443Z" hostname="localhost" time="0.5">
core-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.search.SearchModuleNoNetworkPolicyTest.xml:<testsuite name="com.theperfect.core.search.SearchModuleNoNetworkPolicyTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:29.946Z" hostname="localhost" time="0.071">
core-security/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.security.CoreSecuritySkeletonTest.xml:<testsuite name="com.theperfect.core.security.CoreSecuritySkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:04.605Z" hostname="localhost" time="0.01">
core-storage/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.storage.CoreStorageSkeletonTest.xml:<testsuite name="com.theperfect.core.storage.CoreStorageSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:10.344Z" hostname="localhost" time="0.011">
core-storage/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.storage.inventory.LocalFileInventoryEnumeratorTest.xml:<testsuite name="com.theperfect.core.storage.inventory.LocalFileInventoryEnumeratorTest" tests="2" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:10.409Z" hostname="localhost" time="0.201">
core-testing/build/test-results/testDebugUnitTest/TEST-com.theperfect.core.testing.CoreTestingSkeletonTest.xml:<testsuite name="com.theperfect.core.testing.CoreTestingSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:08.453Z" hostname="localhost" time="0.061">
feature-browser/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.browser.FeatureBrowserSkeletonTest.xml:<testsuite name="com.theperfect.feature.browser.FeatureBrowserSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:11.011Z" hostname="localhost" time="0.011">
feature-search/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.search.FeatureSearchSkeletonTest.xml:<testsuite name="com.theperfect.feature.search.FeatureSearchSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:29.021Z" hostname="localhost" time="0.009">
feature-settings/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.settings.FeatureSettingsSkeletonTest.xml:<testsuite name="com.theperfect.feature.settings.FeatureSettingsSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:31.337Z" hostname="localhost" time="0.013">
feature-vault/build/test-results/testDebugUnitTest/TEST-com.theperfect.feature.vault.FeatureVaultSkeletonTest.xml:<testsuite name="com.theperfect.feature.vault.FeatureVaultSkeletonTest" tests="1" skipped="0" failures="0" errors="0" timestamp="2026-12-06T07:01:31.915Z" hostname="localhost" time="0.01">
```

### 3.2 Android Lint & Merged Debug Manifest Permission Check

- **Command:** `gradle lintDebug --console=plain && grep -n "uses-permission" app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml`
- **Exit Code:** `0`
- **Result:** `BUILD SUCCESSFUL in 1m 14s` (`529 actionable tasks: 323 executed, 12 from cache, 194 up-to-date`)
- **Merged Manifest `uses-permission` Output (verbatim):**
```text
15:    <uses-permission android:name="com.theperfectfilemanager.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />
```
  - Confirms zero `INTERNET`, zero `ACCESS_NETWORK_STATE`, and zero `MANAGE_EXTERNAL_STORAGE` in the merged debug APK manifest.

### 3.3 Debug APK Compilation (`compile_applet`)

- **Tool:** `compile_applet`
- **Timestamp:** `2026-12-05T23:02:00-08:00` → `2026-12-05T23:04:20-08:00`
- **Result:** `Build succeeded - the applet is compiled`

## 4. Explicitly NOT VERIFIED (Honesty Boundary)

1. **Real ML Kit OCR Accuracy & Device Execution (`MlKitDeviceOcrTest`):** `MlKitDeviceOcrTest` was compiled only; it has **not** executed on a physical Android device. Real bundled ML Kit Latin & Devanagari recognition accuracy and `PdfRenderer` rendering on `english_sample.png`, `devanagari_sample.png`, and `scanned_sample.pdf` remain **`NOT VERIFIED`**.
2. **GitHub Actions CI (`./gradlew`):** Not run in sandbox; requires owner push from AI Studio to `origin/main` and verification of the resulting CI run.
3. **SQLCipher AES-256 On-Disk Encryption (`libsqlcipher.so`):** Room v1→v4 migration tests ran on unencrypted `sqlite-bundled-jvm`; real Android SQLCipher disk encryption remains **`NOT VERIFIED`**.
4. **ML Kit Legal Terms (`OD-07`):** Recorded in `docs/PLATFORM_VERIFICATION.md` as **`NOT VERIFIED` (`PENDING-HUMAN-LEGAL`)**.
