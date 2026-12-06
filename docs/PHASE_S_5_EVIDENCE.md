# Phase S5 Evidence — Incremental Indexing, Pause/Resume, Exclusions, Delete-Index & Crash Recovery (`com.theperfectfilemanager`)

Status: **SANDBOX-PASS (Unit, Crash-Injection, Room v5->v6 Migration, Lint & Debug APK Build)**
Real Device Battery/Thermal Sensors, Physical SD Card Unmount/Mount, SQLCipher Disk Encryption & GitHub CI: **NOT VERIFIED**

## 1. Scope Implemented

- **`:core-model` (`IndexControlModels.kt`):**
  - `IndexPauseReason` (`NONE`, `USER_REQUESTED`, `LOW_BATTERY`, `THERMAL_PRESSURE`), `IndexRunStatus` (`IDLE`, `RUNNING`, `PAUSED`, `COMPLETED`, `FAILED`), `DeviceIndexingConditions`, `DeviceHealthProvider`, `IndexCheckpointRecord`, `ExcludedFolderRecord`, `IndexControlStore`, `SearchMatchType`, `UnifiedSearchResultItem`.
- **`:core-data` (Room Schema v6 + `MIGRATION_5_6` + KSP `6.json`):**
  - `IndexCheckpointEntity` (`index_control_checkpoint`) and `ExcludedFolderEntity` (`excluded_folders`) persisted inside the encrypted database so checkpoints and user-excluded folder paths survive crashes and restarts without plaintext sidecars.
  - `IndexControlDao`, `RoomIndexControlStore`, exposed as `EncryptedVaultSession.indexControlStore`.
  - `ThePerfectDatabase.SCHEMA_VERSION = 6`, `DatabaseMigrations.MIGRATION_5_6`, and KSP-exported `core-data/schemas/com.theperfect.core.data.db.ThePerfectDatabase/6.json`.
- **`:core-storage` (`AndroidDeviceHealthProvider.kt`):**
  - Zero-permission Android runtime reader for battery percentage/charging state (`BatteryManager`) and thermal status (`PowerManager.currentThermalStatus` on API 29+, safe fallback on API 26–28).
- **`:core-search` (`ResumableIndexController.kt`):**
  - **Incremental indexing:** Skips unchanged files whose size, `lastModifiedEpochMs`, MIME type, and media type match; reprocesses only new or modified files.
  - **Pause & resume:** Halts cleanly on user request, discharging battery `< 20%` (`LOW_BATTERY`), or thermal throttling (`THERMAL_PRESSURE`), persisting durable checkpoint progress.
  - **Folder exclusions:** Persists excluded folders, merges them into `IndexScanPolicy`, and immediately purges any already-indexed files, OCR records, and embeddings inside the excluded subtree.
  - **One-click index delete:** `deleteEntireIndex()` deletes `indexed_files` (triggering SQLite `ON DELETE CASCADE` to `ocr_text_entries` and `embedding_vectors`), clears OCR/embedding stores, and resets checkpoint state.
  - **Crash recovery:** Persists checkpoint after every committed file; crash-injection test verifies abrupt crash mid-batch + fresh controller restart resumes strictly after `lastProcessedCanonicalPath` with zero duplicate work.
  - **Vault safety:** Unconditionally rejects vault roots and `the_perfect_vault.db*`.

## 2. Sandbox Commands & Verbatim Results

### A. Room KSP Schema Export (`6.json`)
Command:
```text
gradle :core-data:kspDebugKotlin --console=plain
```
Exit code: `0`
Result:
```text
BUILD SUCCESSFUL in 43s
Exported: core-data/schemas/com.theperfect.core.data.db.ThePerfectDatabase/6.json
```

### B. Full Unit, Migration & Crash-Injection Test Rerun (All 14 Modules)
Command:
```text
gradle testDebugUnitTest --rerun --console=plain
```
Exit code: `0`
Result:
```text
BUILD SUCCESSFUL in 12s
TOTAL_SUITES=33 TOTAL_TESTS=77 FAILURES=0 ERRORS=0 SKIPPED=0
```
Verbatim JUnit XML summary across all 33 suites:
- `com.theperfectfilemanager.ManifestSecurityPolicyTest`: tests=5, failures=0, errors=0, skipped=0
- `com.theperfectfilemanager.VersionCatalogPolicyTest`: tests=3, failures=0, errors=0, skipped=0
- `com.theperfect.core.backup.CoreBackupSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest`: tests=4, failures=0, errors=0, skipped=0 *(includes full v1->v2->v3->v4->v5->v6 schema parity + data preservation + ON DELETE CASCADE check)*
- `com.theperfect.core.data.EncryptedDatabasePolicyTest`: tests=5, failures=0, errors=0, skipped=0
- `com.theperfect.core.data.FloatVectorBlobCodecTest`: tests=5, failures=0, errors=0, skipped=0
- `com.theperfect.core.drive.CoreDriveSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.model.CoreModelSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.ocr.BundledMlKitPolicyTest`: tests=3, failures=0, errors=0, skipped=0
- `com.theperfect.core.ocr.CoreOcrSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.ocr.OcrFixtureContractTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.ocr.OnDeviceOcrProcessorTest`: tests=5, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.CoreSearchSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.FileInventoryIndexerTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.ResumableIndexControllerTest`: tests=5, failures=0, errors=0, skipped=0 *(incremental, low-battery/thermal pause & resume, folder exclusion purge, one-click delete, crash-injection restart resume)*
- `com.theperfect.core.search.S3HonestyAndNoHeuristicPolicyTest`: tests=3, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.SearchModuleNoNetworkPolicyTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.SemanticEmbeddingIndexerAndSearchTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.search.VectorMathAndChunkerTest`: tests=4, failures=0, errors=0, skipped=0
- `com.theperfect.core.security.CoreSecuritySkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.security.PassphrasePolicyAndWrapperTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.security.PersistedVaultLockoutControllerTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.security.VaultBlobCipherAndSubkeyTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.security.VaultKeyManagerAndPolicyTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.storage.CoreStorageSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.core.storage.inventory.LocalFileInventoryEnumeratorTest`: tests=2, failures=0, errors=0, skipped=0
- `com.theperfect.core.testing.CoreTestingSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.feature.browser.FeatureBrowserSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.feature.search.FeatureSearchSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.feature.search.SearchUiViewModelTest`: tests=5, failures=0, errors=0, skipped=0
- `com.theperfect.feature.settings.FeatureSettingsSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.feature.vault.FeatureVaultSkeletonTest`: tests=1, failures=0, errors=0, skipped=0
- `com.theperfect.feature.vault.VaultSessionControllerTest`: tests=2, failures=0, errors=0, skipped=0

### C. Android Lint, Debug APK & Merged Manifest
Commands:
```text
gradle lintDebug --console=plain
gradle :app:assembleDebug --console=plain
compile_applet
grep -E 'uses-permission|android:allowBackup' app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml
```
Exit codes: `0`
Results:
- `gradle lintDebug`: `BUILD SUCCESSFUL in 1m`
- `gradle :app:assembleDebug`: `BUILD SUCCESSFUL in 10s`
- `compile_applet`: `Build succeeded - the applet is compiled`
- Merged manifest permissions: `com.theperfectfilemanager.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` only (`android:allowBackup="false"`, zero `INTERNET`, zero `MANAGE_EXTERNAL_STORAGE`).

## 3. Explicitly NOT VERIFIED Items

1. **Real Android hardware battery/thermal sensor transitions (`AndroidDeviceHealthProvider`):** `NOT VERIFIED` (tested via fake `DeviceHealthProvider` on JVM).
2. **Physical removable SD card mount/unmount during indexing:** `NOT VERIFIED` (tested via fake volumes on JVM).
3. **SQLCipher AES-256 on-disk encryption (`libsqlcipher.so`):** `NOT VERIFIED` (Room v1->v6 migration ran against unencrypted `sqlite-bundled-jvm`).
4. **S-3 model license verification & real on-device embedding inference:** `NOT VERIFIED / STOP`.
5. **GitHub Actions CI on remote `origin/main`:** `NOT VERIFIED` until owner pushes via AI Studio GitHub Push.
