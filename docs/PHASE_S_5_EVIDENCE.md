# Phase S5 Evidence — Incremental Indexing, Pause/Resume, Exclusions, Delete-Index & Crash Recovery (`com.theperfectfilemanager`)

Status: **VERIFIED (CI)** — `origin/main` commit `959c33b` (`"feat(search): implement search UI and index control"`)
Device-Only Checks (Battery/Thermal Sensors, Physical SD Card, SQLCipher Disk Encryption): **NOT VERIFIED**

## 1. CI Verification Record (`origin/main`)

- **Commit:** `959c33b` (`"feat(search): implement search UI and index control"`)
- **GitHub Actions CI Status:** **GREEN — VERIFIED (CI)**
  - Unit tests across all 14 modules: **33 suites, 77 tests, 0 failures**
  - Android Lint (`lintDebug`): **PASS**
  - Debug APK build (`:app:assembleDebug`): **PASS**
  - Artifacts: `ci-reports` uploaded
- **Room Schema:** `ThePerfectDatabase.SCHEMA_VERSION = 6` (`6.json` exported)
- **Security & Privacy Invariants (CI-checked):**
  - Zero ML model binaries (`.tflite`, `.onnx`, `.task`, `.ort`, `.gguf`) in the repository
  - Zero `INTERNET` or `MANAGE_EXTERNAL_STORAGE` permissions in merged manifests (`core-ocr` contains only a `tools:node="remove"` rule for `INTERNET`)
  - `android:allowBackup="false"`

## 2. Deliverables Mapped to Covering Test Classes

| Deliverable | Files | Covering Test Class(es) |
|---|---|---|
| Durable index control & exclusion models (`IndexCheckpointRecord`, `ExcludedFolderRecord`, `DeviceIndexingConditions`, `IndexControlStore`) | `core-model/src/main/java/com/theperfect/core/model/search/IndexControlModels.kt` | `com.theperfect.core.search.ResumableIndexControllerTest`, `com.theperfect.core.model.CoreModelSkeletonTest` |
| Room Schema v6 (`index_control_checkpoint`, `excluded_folders`), `MIGRATION_5_6`, KSP `6.json`, `RoomIndexControlStore`, and `ON DELETE CASCADE` on `indexed_files` | `core-data/src/main/java/com/theperfect/core/data/entity/IndexControlEntities.kt`, `dao/IndexControlDao.kt`, `repository/RoomIndexControlStore.kt`, `db/ThePerfectDatabase.kt`, `db/DatabaseMigrations.kt`, `db/EncryptedDatabaseFactory.kt`, `core-data/schemas/.../6.json` | `com.theperfect.core.data.DatabaseMigrationAndForeignKeyTest`, `com.theperfect.core.data.EncryptedDatabasePolicyTest`, `com.theperfect.core.data.FloatVectorBlobCodecTest` |
| Incremental indexing (size/mtime diffing), vault exclusion, battery/thermal pause & resume, folder exclusion + subtree purge, one-click delete-index, crash-injection recovery | `core-search/src/main/java/com/theperfect/core/search/ResumableIndexController.kt` | `com.theperfect.core.search.ResumableIndexControllerTest`, `com.theperfect.core.search.FileInventoryIndexerTest`, `com.theperfect.core.search.SearchModuleNoNetworkPolicyTest` |
| Zero-permission Android battery & thermal condition reader | `core-storage/src/main/java/com/theperfect/core/storage/health/AndroidDeviceHealthProvider.kt` | `com.theperfect.core.storage.CoreStorageSkeletonTest`, `com.theperfect.core.storage.inventory.LocalFileInventoryEnumeratorTest` *(JVM fakes only; Android sensor APIs are `NOT VERIFIED`)* |

## 3. Device-Only Checks (`NOT VERIFIED`)

| Check | Status | Exact Verification Test or Manual Step Required |
|---|---|---|
| Real Android battery level, charging state, and `PowerManager.currentThermalStatus` (`AndroidDeviceHealthProvider`) | `NOT VERIFIED` | Install debug APK on a physical Android device (API 29+), trigger indexing while discharging below 20% or simulate battery/thermal states via `adb shell dumpsys battery set level 15` / thermal status, and verify indexing pauses with persisted checkpoint and resumes when plugged in. |
| Physical removable SD card mount/unmount during or between indexing runs | `NOT VERIFIED` | Insert a formatted microSD card on a physical Android device, index files across internal + SD storage, eject/unmount the SD card, verify mounted-only pruning preserves unmounted SD rows or handles re-mount cleanly without crash. |
| SQLCipher AES-256 on-disk encryption of v6 tables (`libsqlcipher.so`) | `NOT VERIFIED` | Open `the_perfect_vault.db` on a physical Android device, inspect raw file bytes to verify ciphertext (non-SQLite plaintext header), and verify wrong-key open fails cleanly. |
| Keystore TEE/StrongBox & `BiometricPrompt` | `NOT VERIFIED` | Run vault setup, unlock, background lock, and lockout reset checks on a physical Android device with hardware-backed Keystore and biometric credentials enrolled. |
| ML Kit OCR accuracy (`MlKitDeviceOcrTest`) | `NOT VERIFIED` | Run `core-ocr` instrumented `MlKitDeviceOcrTest` on a physical Android device against English, Devanagari, and scanned PDF fixtures. |
| Compose Search UI rendering & APK size measurement | `NOT VERIFIED` | Run Compose instrumented UI test on device/emulator for `SearchScreen` and measure built APK size on disk. |
