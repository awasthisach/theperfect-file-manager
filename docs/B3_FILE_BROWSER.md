# File Browser Architecture & S-2 Storage Access Design (Item B3)

- **Status:** Rewritten for Owner Decision `S-2` (`OD-20`) and implemented in Item B3
- **Base:** `origin/main` `9229efc` (B1, B2, S2-perm, B4, and A3 applied; no commit, no push, no new branch)
- **Target Modules:** `:core-model`, `:core-storage`, `:feature-browser`, `:app`
- **SDK Range (`OD-16`, `app/build.gradle.kts:14-15`):** `minSdk = 26` (Android 8.0) .. `targetSdk = 36`
- **Hard Policy Boundaries:**
  - `S-2` / `OD-20`: API 30+ uses `MANAGE_EXTERNAL_STORAGE` (personal use only, already declared in `AndroidManifest.xml`); Play declaration (`OD-21`) remains deferred and untouched.
  - API 26–29 uses **Storage Access Framework (SAF)** fallback (`ACTION_OPEN_DOCUMENT_TREE` folder picker) with **zero** fallback to legacy `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE`.
  - **Search boundary (`SEC-K`):** SAF v1 is browsing-only. The existing filesystem-path search indexer runs only while All-Files Access is granted; SAF URI indexing is not implemented. Permission revocation clears visible results and blocks new searches but does not erase persisted encrypted index metadata.
  - Vault files are shown in the browser **only** while the Vault is unlocked; locked Vault exposes zero metadata, counts, or filenames.
  - `OD-12`: All UI text, string resources, and B3 documentation strictly use plain file-browser and on-device search wording only.
  - Zero new permissions and zero network calls.

---

## 1. Existing S-2 Permission & Storage State (Verified From Code)

1. **`app/src/main/AndroidManifest.xml`:**
   - Declares exactly **one** `<uses-permission>`: `android.permission.MANAGE_EXTERNAL_STORAGE` (with comment `S-2, personal use only, OD-20; Play declaration OD-21 deferred`).
   - Hardens backup rules (`android:allowBackup="false"`, `backup_rules.xml`, `data_extraction_rules.xml`).
   - Enforced by `ManifestSecurityPolicyTest.kt` (`app/src/test/java/com/theperfectfilemanager/ManifestSecurityPolicyTest.kt`). Item B3 adds **zero** permissions.
2. **`core-model/.../AllFilesAccessPermission.kt` (`AllFilesAccessGate` & `AllFilesAccessStatus`):**
   - `AllFilesAccessStatus.GRANTED` — API 30+ and `Environment.isExternalStorageManager() == true`.
   - `AllFilesAccessStatus.REQUIRED` — API 30+ and all-files access has not been granted yet.
   - `AllFilesAccessStatus.NOT_SUPPORTED` — API 26–29 where `MANAGE_EXTERNAL_STORAGE` does not exist; legacy storage permissions are intentionally not used.
3. **`core-storage/.../AndroidAllFilesAccessGate.kt`:**
   - Checks `sdkIntProvider() < Build.VERSION_CODES.R` -> `NOT_SUPPORTED`; otherwise checks `externalStorageManagerCheck()` -> `GRANTED` or `REQUIRED`.
4. **`core-storage/.../AndroidStorageVolumeProvider.kt`:**
   - Gated by `AllFilesAccessGate`. Returns full volume roots (`StorageVolume.directory`) across internal storage and mounted removable SD cards **only** when `AllFilesAccessStatus.GRANTED`; returns `emptyList()` on `REQUIRED` and `NOT_SUPPORTED`.
5. **No-Network Enforcement (`core-search/.../SearchModuleNoNetworkPolicyTest.kt`):**
   - Scans `core-storage/src/main` (alongside `core-search`, `core-ocr`, `feature-search`) to verify zero network API references. Item B3 extends static no-network and `OD-12` checks to `:feature-browser`.

---

## 2. API 30+ vs API 26–29 Storage Path Selection (`AllFilesAccessGate` Wiring)

`BrowserUiViewModel` resolves its active `BrowserAccessMode` directly from the existing `AllFilesAccessGate.currentStatus()` contract (injected from `AppGraph.allFilesAccessGate` so Browser and Search share the exact same runtime truth):

```text
AllFilesAccessGate.currentStatus()
  │
  ├── AllFilesAccessStatus.GRANTED (API 30+, Environment.isExternalStorageManager() == true)
  │     └──► BrowserAccessMode.MANAGE_ALL_FILES (MANAGE path)
  │            • Reads mounted storage roots from StorageVolumeProvider (AndroidStorageVolumeProvider)
  │            • Navigates folders directly via LocalDirectDirectoryBrowser
  │            • Strictly filters out app-private Vault directories (vaultRootPaths)
  │
  ├── AllFilesAccessStatus.REQUIRED (API 30+, permission not yet granted)
  │     └──► BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED
  │            • Does NOT enumerate volumes or fall back to legacy permissions
  │            • Shows clear explanation + button opening Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
  │            • Refreshes automatically on Activity ON_RESUME (and via manual re-check button)
  │
  └── AllFilesAccessStatus.NOT_SUPPORTED (API 26–29)
        └──► BrowserAccessMode.SAF_FALLBACK (SAF path)
               • Does NOT call StorageVolumeProvider or request legacy READ/WRITE_EXTERNAL_STORAGE
               • Shows SAF Folder Picker button launching ActivityResultContracts.OpenDocumentTree()
               • Persists granted tree URIs via takePersistableUriPermission + FileSafTreeGrantStore
               • Lists and browses children via framework DocumentsContract (buildChildDocumentsUriUsingTree)
               • Supports disconnecting a granted folder (releasePersistableUriPermission + store removal)
```

### 2.1 API 30+ (`MANAGE_ALL_FILES` / `ALL_FILES_PERMISSION_REQUIRED`)

- **Volume discovery:** Uses the existing `AndroidStorageVolumeProvider` (already gated on `AllFilesAccessGate`), displaying internal storage and mounted removable SD volumes.
- **Directory listing (`LocalDirectDirectoryBrowser`):** Lists files and subdirectories under a chosen volume root via `java.io.File.listFiles()` on `Dispatchers.IO`, computing canonical paths and skipping any entry whose canonical path equals or lies inside `defaultSearchScanPolicy(appContext).vaultRootPaths` (`filesDir/vault`, `noBackupFilesDir/vault_security`, and the SQLCipher database directory).
- **Navigation:** Maintains a breadcrumb stack (`BrowserBreadcrumb(id, label)`) and supports tapping any ancestor breadcrumb or pressing system Back (`BackHandler`) to move up without escaping the selected volume root.

### 2.2 API 26–29 (`SAF_FALLBACK` & SAF Folder Picker)

- **Why SAF on API 26–29:** `MANAGE_EXTERNAL_STORAGE` was introduced in Android 11 (API 30). Per `S-2`, API 26–29 never falls back to legacy `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE`; instead, `AndroidAllFilesAccessGate` returns `NOT_SUPPORTED`, which switches the Browser directly to the SAF folder picker flow.
- **Zero-dependency framework `DocumentsContract` (`assistant default`):** Uses Android platform `android.provider.DocumentsContract` and `ContentResolver` directly (available since API 21, below `minSdk = 26`) without adding `androidx.documentfile`.
- **SAF Folder Picker Flow (`BrowserDestination` in `AppShell.kt`):**
  1. User taps **"Choose Folder (SAF)"** (`testTag("browser_pick_saf_folder_button")`), launching `ActivityResultContracts.OpenDocumentTree()`.
  2. On grant result (`Uri != null`), `AndroidSafTreeBrowser.takePersistableReadPermission(treeUri)` requests persistable read access via `ContentResolver.takePersistableUriPermission(treeUri, FLAG_GRANT_READ_URI_PERMISSION)`.
  3. `SafUriValidator` verifies the URI uses `content://` (rejecting `file://`, `http://`, `https://`, blank strings, and raw `/storage/...` paths).
  4. `FileSafTreeGrantStore` (`assistant default`) persists `(treeUriString, displayLabel, grantedAtEpochMs)` atomically to `File(appContext.noBackupFilesDir, "browser/saf_grants.properties")`.
  5. On refresh/startup, `AndroidSafTreeBrowser` reconciles persisted grants against `contentResolver.persistedUriPermissions` so revoked grants are pruned honestly.
  6. Browsing inside a granted folder queries `DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)` with a minimal projection (`COLUMN_DOCUMENT_ID`, `COLUMN_DISPLAY_NAME`, `COLUMN_MIME_TYPE`, `COLUMN_SIZE`, `COLUMN_LAST_MODIFIED`).
  7. Tapping **"Remove"** on a granted folder calls `releasePersistableReadPermission(treeUri)` and removes it from `FileSafTreeGrantStore`.

---

## 3. Vault Content Visibility Isolation

- **Locked by default:** While `VaultSessionController.state` is `NotInitialized`, `Locked`, or `RecoveryRequired`, `BrowserUiState.isVaultUnlocked` is `false` and `BrowserUiState.unlockedVaultItems` is strictly `emptyList()`. The **"Unlocked Vault"** UI section is not rendered.
- **Defense-in-depth enforcement in `BrowserUiViewModel.updateVaultVisibility(isUnlocked, items)`:** Whenever `isUnlocked == false`, `BrowserUiViewModel` forcibly sets `unlockedVaultItems = emptyList()` even if a caller passes a non-empty list.
- **Unlocked visibility:** Only when `VaultUiViewModel.uiState` reports `VaultState.Unlocked` does `AppShell.kt` pass the active `VaultItemRecord` list to `BrowserUiViewModel`. The instant the Vault locks (manual lock or inactivity timeout), `unlockedVaultItems` clears immediately.
- **Filesystem isolation:** `LocalDirectDirectoryBrowser` always excludes `vaultRootPaths` (`filesDir/vault`, `noBackupFilesDir/vault_security`, and `databases/`) so raw `.tpvb` blobs and encrypted database files are never exposed in regular folder browsing.

---

## 4. Engineering Defaults Chosen (`assistant default`)

1. **SAF Grant Persistence (`assistant default`):** `FileSafTreeGrantStore` stores granted SAF tree URIs in `File(appContext.noBackupFilesDir, "browser/saf_grants.properties")` using atomic temp-file write + rename (excluded from cloud backup, zero new dependencies, JVM round-trip testable).
2. **Framework `DocumentsContract` without `DocumentFile` (`assistant default`):** Queries child documents in a single `ContentResolver.query` cursor pass per folder instead of per-attribute `DocumentFile` IPC calls, keeping `:core-storage` dependency-free.
3. **Sorting (`assistant default`):** Folders-first deterministic ordering across `NAME`, `DATE_MODIFIED`, and `SIZE` (`ASCENDING` / `DESCENDING`) with case-insensitive `displayName` tie-breaker (`Locale.ROOT`).
4. **Navigation Shell Placement (`assistant default`):** Adds `AppShellRoutes.BROWSER = "browser"` (`nav_tab_browser`) as a bottom-navigation tab alongside existing `SEARCH` and `VAULT` tabs without modifying `AppShellRoutes.SEARCH`, `AppShellRoutes.VAULT`, `AppShellRoutes.START_DESTINATION`, `nav_tab_search`, or `nav_tab_vault`.
5. **Staged Import/Export Scope (`assistant default`):** Staged Vault import/export actions are **NOT IMPLEMENTED** in Item B3 and are omitted from the UI so no dead-end buttons exist; Item B3 focuses on S-2 dual-path browsing (API 30+ MANAGE vs API 26–29 SAF folder picker) and Vault unlock-gated visibility.

---

## 5. Automated Test Plan & `NOT VERIFIED` Boundaries

### Automated JVM Verification (`:core-storage`, `:feature-browser`, `:app`)
- **API 26–29 SAF Path Test (`BrowserUiViewModelTest`):** With `AndroidAllFilesAccessGate(sdkIntProvider = { 29 })` returning `NOT_SUPPORTED`, asserts `accessMode == BrowserAccessMode.SAF_FALLBACK`, zero calls to direct `StorageVolumeProvider`, full SAF folder pick -> persist -> list -> navigate subfolder -> `navigateUp()` -> remove flow.
- **API 30+ MANAGE Path Test (`BrowserUiViewModelTest`):** With `AndroidAllFilesAccessGate(sdkIntProvider = { 30 }, externalStorageManagerCheck = { true })` returning `GRANTED`, asserts `accessMode == BrowserAccessMode.MANAGE_ALL_FILES`, volumes enumerated from `StorageVolumeProvider`, direct folder listing and breadcrumb navigation work, and `vaultRootPaths` are excluded.
- **API 30+ Required -> Granted Transition Test (`BrowserUiViewModelTest`):** Starts with `REQUIRED` -> `ALL_FILES_PERMISSION_REQUIRED` (zero volumes listed), flips gate to `GRANTED`, calls `refreshAccessStatus()`, and asserts immediate transition to `MANAGE_ALL_FILES`.
- **Vault Unlock-Only Visibility Test (`BrowserUiViewModelTest`):** Proves locked state always yields `emptyList()`, unlocked state surfaces vault items, and re-locking immediately clears `unlockedVaultItems`.
- **SAF URI Validation & Grant Store Tests (`SafUriValidatorAndGrantStoreTest`):** Verifies `content://` acceptance, rejects `file://` / `http://` / raw paths, and verifies `FileSafTreeGrantStore` disk round-trip persistence.
- **Direct Directory Vault Exclusion Test (`LocalDirectDirectoryBrowserTest`):** Verifies real temp-directory listing skips any directory under `excludedRootPaths`.
- **Static Policy Tests (`FeatureBrowserPolicyTest`, `SearchModuleNoNetworkPolicyTest`, `ManifestSecurityPolicyTest`):** Enforce zero network API references, zero `OD-12` prohibited terms, and unchanged single `MANAGE_EXTERNAL_STORAGE` manifest permission.

### `NOT VERIFIED` on Physical Device
- Real Android system SAF folder picker (`ACTION_OPEN_DOCUMENT_TREE`), persistable URI grant survival across app kill/reboot, and OEM DocumentsUI restrictions.
- Physical removable SD card / USB OTG mounting, unmounting, and volume enumeration across devices.
- Real runtime behavior differences across Android OS versions API 26 through API 36 (Android 8–16), including `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` on API 30+ vs SAF picker on API 26–29.
