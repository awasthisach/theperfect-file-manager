# Item S2-perm: `MANAGE_EXTERNAL_STORAGE` Personal-Use Permission & Runtime Gate

- **Owner Authority:** `S-2` (approved for personal use only under `OD-20`), `OD-21` (Google Play declaration deferred — untouched in this item), `OD-12` (no `"AI"`, `"neural"`, or `"semantic"` claims in UI/text).
- **Scope:** Add `android.permission.MANAGE_EXTERNAL_STORAGE` as the sole declared permission in `:app`, gate local indexing and full-volume root enumeration on a runtime `Environment.isExternalStorageManager()` check (API 30+), report `NOT SUPPORTED` on API 26–29 without legacy storage permission fallbacks (leaving API 26–29 to SAF fallback), and display a dedicated permission-explanation screen with a button that opens `Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`.
- **Unchanged Boundaries:** Zero network permissions or network APIs, zero ML binaries, zero Play declaration work (`OD-21` deferred), and zero Vault changes (`:core-security`, `:feature-vault`, `VaultScreen.kt`, `VaultSearchIsolationTest.kt` untouched).

---

## 1. Existing Implementation Observed Before S2-perm (From Code)

1. **`app/src/main/AndroidManifest.xml` (lines 1–28):**
   - Declares **zero `<uses-permission>` elements**.
   - Hardens backup rules with `android:allowBackup="false"` (line 6), `android:dataExtractionRules="@xml/data_extraction_rules"` (line 7), and `android:fullBackupContent="@xml/backup_rules"` (line 8).
   - Declares a single launcher activity `.MainActivity` (lines 14–24).

2. **`core-ocr/src/main/AndroidManifest.xml` (lines 1–18):**
   - Explicitly removes transitive `android.permission.INTERNET` (lines 10–12) and `android.permission.ACCESS_NETWORK_STATE` (lines 13–15) via `tools:node="remove"` so the merged APK never gains network permissions.

3. **`app/src/test/java/com/theperfectfilemanager/ManifestSecurityPolicyTest.kt` (lines 38–43):**
   - `staticCheck_manifest_declaresZeroPermissionsInPhase1()` parses `app/src/main/AndroidManifest.xml` and asserts `permissions.length == 0`.
   - Other checks in the file verify `allowBackup="false"` (lines 30–36), backup exclusion domains (lines 45–67), `app_name == "The Perfect"` (lines 69–81), and `BuildConfig.APPLICATION_ID == "com.theperfectfilemanager"` (lines 83–86).

4. **`core-storage/src/main/java/com/theperfect/core/storage/inventory/AndroidStorageVolumeProvider.kt` (lines 1–74):**
   - Implements `StorageVolumeProvider` (`core-model/.../FileInventoryModels.kt:90-92`).
   - On API 30+ (lines 26–48): calls `StorageManager.storageVolumes` and maps `volume.directory` to `StorageVolumeDescriptor` **without checking `Environment.isExternalStorageManager()`**.
   - On API 26–29 or when `descriptors.isEmpty()` (lines 50–60): falls back to deprecated `Environment.getExternalStorageDirectory()` and `Environment.getExternalStorageState()`, rather than marking API 26–29 as `NOT SUPPORTED` for all-files access.
   - Has **no** unit test covering `AndroidStorageVolumeProvider` directly (`core-storage/src/test/...` only contains `CoreStorageSkeletonTest.kt` and `LocalFileInventoryEnumeratorTest.kt`).

5. **Permission & Indexing Code Across `:feature-search` and `:app`:**
   - **No runtime permission gate existed** anywhere in `core-model`, `core-storage`, `core-search`, `feature-search`, or `app` (verified via grep for `MANAGE_EXTERNAL_STORAGE` and `isExternalStorageManager` -> zero code hits).
   - `feature-search/src/main/java/com/theperfect/feature/search/SearchUiState.kt` (lines 14–58): `isStartOrResumeEnabled` (lines 50–51) checked only `isIndexStoreWired`, with no permission state field.
   - `feature-search/src/main/java/com/theperfect/feature/search/SearchUiViewModel.kt` (lines 22–192): `startOrResumeIndexing()` (lines 157–192) checked only `if (!isIndexStoreWired) return`, with no permission gate.
   - `feature-search/src/main/java/com/theperfect/feature/search/SearchScreen.kt` (lines 82–225): always rendered the search and index controls directly, with no permission explanation screen or system settings launcher.
   - `app/src/main/java/com/theperfectfilemanager/AppGraph.kt` (lines 60–182): constructed `AndroidStorageVolumeProvider(appContext)` at line 63 and `SearchUiViewModel` at lines 174–181 without any permission gate.
   - `app/src/main/java/com/theperfectfilemanager/AppShell.kt` (lines 138–151, 223–256): rendered `SearchScreen` without a permission-settings launcher or `ON_RESUME` permission refresh.

6. **Policy & Tracking Docs:**
   - `docs/OWNER_DECISIONS.md` (`S-2`, `OD-20`, `OD-21`, `OD-12`) & `docs/OWNER_DECISIONS_ADDENDUM_2026-12-06.md`: approve `MANAGE_EXTERNAL_STORAGE` for personal use only (`OD-20`), defer Play declaration (`OD-21`), and keep `"AI"` / `"neural"` / `"semantic"` UI wording prohibited under `OD-12`.
   - `docs/PERMISSIONS.md`: still reflects the Phase 0 zero-permission table (no code dependency; Play declaration remains deferred per `OD-21`).

---

## 2. Target S2-perm Design

### 2.1 Manifest Declaration (`app/src/main/AndroidManifest.xml`)
Add **only** one `<uses-permission>` element immediately before `<application>`:

```xml
<!-- S-2, personal use only, OD-20; Play declaration OD-21 deferred -->
<uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE" />
```

- Zero other `<uses-permission>` entries are added.
- Any Android Lint warning on `MANAGE_EXTERNAL_STORAGE` (such as `ScopedStorage`) is **not** suppressed and is reported verbatim in verification output.

### 2.2 Runtime Permission Gate & Volume Root Enumeration

1. **Shared Contract (`:core-model` — `AllFilesAccessPermission.kt`, `assistant default`):**
   - `enum class AllFilesAccessStatus { GRANTED, REQUIRED, NOT_SUPPORTED }`
   - `fun interface AllFilesAccessGate { fun currentStatus(): AllFilesAccessStatus }`
   - Keeps `:core-storage`, `:feature-search`, and `:app` aligned on a single pure-Kotlin contract without adding new Gradle module dependencies.

2. **Android Runtime Check (`:core-storage` — `AndroidAllFilesAccessGate.kt`, `assistant default`):**
   - Checks `Build.VERSION.SDK_INT >= Build.VERSION_CODES.R` (API 30+).
   - On API 30+: returns `GRANTED` if `Environment.isExternalStorageManager()` is `true`, otherwise `REQUIRED`.
   - On API 26–29: returns `NOT_SUPPORTED` immediately. Does **not** request or fall back to legacy `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE`; API 26–29 remains on SAF fallback.
   - Injects `sdkIntProvider` and `externalStorageManagerCheck` lambdas so all three branches are deterministically unit-testable on the JVM.

3. **Volume Provider Behavior (`:core-storage` — `AndroidStorageVolumeProvider.kt`, `assistant default`):**
   - Injects `permissionGate: AllFilesAccessGate` and `volumeSource: () -> List<RawStorageVolume>` (with convenience `constructor(appContext: Context, permissionGate: AllFilesAccessGate = AndroidAllFilesAccessGate())`).
   - When `permissionGate.currentStatus() != AllFilesAccessStatus.GRANTED`: returns `emptyList()` so no direct external volume root enumeration occurs without explicit all-files access (and removes the deprecated API 26–29 `Environment.getExternalStorageDirectory()` fallback).
   - When `GRANTED`: enumerates full volume roots via `StorageManager.storageVolumes` and `StorageVolume.directory` (API 30+), returning `StorageVolumeDescriptor` entries for internal storage and mounted removable SD cards.

4. **Indexing Gate & Permission Screen (`:feature-search` & `:app`, `assistant default`):**
   - `SearchUiState` exposes `allFilesAccessStatus: AllFilesAccessStatus`. `isStartOrResumeEnabled` requires `isIndexStoreWired && allFilesAccessStatus == AllFilesAccessStatus.GRANTED`.
   - `SearchUiViewModel.startOrResumeIndexing()` re-checks `allFilesAccessGate.currentStatus()` first; if not `GRANTED`, it updates state and returns without invoking `ResumableIndexController.runOrResume(...)`.
   - `SearchUiViewModel.refreshAllFilesAccessStatus()` refreshes `allFilesAccessStatus` on demand and on Activity `ON_RESUME` (wired via `LifecycleEventObserver` in `AppShell.kt`) so returning from Android Settings immediately unlocks the Search screen when granted.
   - `SearchScreen` displays a dedicated permission gate screen (`testTag("all_files_access_gate_screen")`) whenever `state.allFilesAccessStatus != AllFilesAccessStatus.GRANTED`:
     - When `REQUIRED` (API 30+): explains why local on-device folder indexing needs all-files access (offline only, Vault excluded, no data leaves device), with a primary button (`testTag("open_all_files_access_settings_button")`) launching `Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` (`package:<packageName>`, with fallback to `Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION` if a device lacks a resolver for the package-scoped intent) and a secondary re-check status button.
     - When `NOT_SUPPORTED` (API 26–29): clearly displays `NOT SUPPORTED` for API 26–29 with no legacy storage fallback and notes SAF fallback instead, omitting the API 30+ settings button.
   - Strict `OD-12` wording check: zero `"AI"`, `"neural"`, or `"semantic"` words in any new UI strings or labels.

---

## 3. Engineering Defaults Chosen (`assistant default`)

1. **`AllFilesAccessStatus` / `AllFilesAccessGate` in `:core-model` (`assistant default`):** Shared pure-Kotlin contract used across `:core-storage`, `:feature-search`, and `:app` so no new Gradle dependencies or Hilt bindings are required.
2. **Default `allFilesAccessGate` parameter in `SearchUiViewModel` (`assistant default`):** Defaults to `AllFilesAccessGate { AllFilesAccessStatus.GRANTED }` for constructor backward compatibility with pre-existing pure search/indexing unit tests, while production `AppGraph` (both wired and unwired `SearchUiViewModel` creation) always injects `AndroidAllFilesAccessGate()`.
3. **API 26–29 `NOT SUPPORTED` handling (`assistant default`):** Returns `AllFilesAccessStatus.NOT_SUPPORTED`, returns `emptyList()` from `AndroidStorageVolumeProvider`, hides the API 30+ settings button, and leaves API 26–29 to SAF fallback without legacy storage permissions.
4. **System Settings Intent resolution (`assistant default`):** Launches `Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` with `Uri.fromParts("package", context.packageName, null)`, falling back to `Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION` only if no activity handles the package-scoped intent, wrapped in `runCatching` to avoid crashes on non-standard builds.
5. **Automatic `ON_RESUME` permission refresh (`assistant default`):** `AppShell` registers a `LifecycleEventObserver` on the Search destination to call `searchViewModel.refreshAllFilesAccessStatus()` whenever the user returns from system settings, plus a manual "Check Permission Status" button on the gate screen.
6. **Gated `AndroidStorageVolumeProvider` (`assistant default`):** Returns full volume roots (`StorageVolume.directory`) only when `AllFilesAccessStatus.GRANTED` and returns `emptyList()` otherwise, removing the deprecated `Environment.getExternalStorageDirectory()` fallback.

---

## 4. Verification Plan & `NOT VERIFIED` Boundaries

### Automated JVM Verification
- `ManifestSecurityPolicyTest` (`:app`): asserts `app/src/main/AndroidManifest.xml` declares **exactly one** `<uses-permission>` equal to `android.permission.MANAGE_EXTERNAL_STORAGE` and fails on any other permission.
- `SearchUiViewModelTest` (`:feature-search`): fake `AllFilesAccessGate` proves `startOrResumeIndexing()` does not start indexing when `REQUIRED` or `NOT_SUPPORTED`, and starts + completes indexing when `GRANTED`.
- `AndroidStorageVolumeProviderTest` (`:core-storage`): fake-volume test proves full volume roots (`StorageVolume.directory`) are returned when `GRANTED` (internal + removable SD), and `emptyList()` is returned when `REQUIRED` or `NOT_SUPPORTED`, plus `AndroidAllFilesAccessGate` API-level branch tests.
- `SearchModuleNoNetworkPolicyTest` (`:core-search`): confirms zero network API references across `core-search`, `core-storage`, `core-ocr`, and `feature-search`.
- `./gradlew lintDebug`: run with zero permission-warning suppression; any reported warning is documented verbatim.

### `NOT VERIFIED` on Physical Device
- Real Android system grant flow via `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` and `Environment.isExternalStorageManager()` toggling on a physical phone.
- Behavioral differences across Android 11, 12, 13, 14, 15, and 16 OEM Settings implementations (and API 26–29 `NOT SUPPORTED` runtime screen rendering).
- Physical removable SD card root access via `StorageVolume.directory` under `MANAGE_EXTERNAL_STORAGE`.
