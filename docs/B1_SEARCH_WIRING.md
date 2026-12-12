# Item B1: Local Search Wiring Design Note

- **Base commit:** `origin/main` (`f5a0b3a`)
- **Scope:** Wire `SearchUiViewModel` and `ResumableIndexController` to real index stores in `:app` while keeping the unwired fallback path and leaving Vault (`B2`), network APIs, and ML models untouched.

---

## 1. Existing Wiring Observed at `f5a0b3a`

1. **`app/src/main/java/com/theperfectfilemanager/MainActivity.kt` (line 11)**
   - Lazily initializes `searchViewModel` by calling `createUnwiredSearchViewModel()` directly.
   - Does not instantiate `AppGraph`.

2. **`app/src/main/java/com/theperfectfilemanager/AppShell.kt` (lines 90–163, 221–309)**
   - `ThePerfectAppShell(searchViewModel)` passes `searchViewModel` state and callbacks (`onSubmitSearch`, `onStartOrResumeIndexing`, `onPauseIndexing`, `onAddExcludedFolder`, `onRemoveExcludedFolder`, `onDeleteEntireIndex`) to `SearchScreen`.
   - `createUnwiredSearchViewModel()` constructs four no-op stub stores (`UnwiredFileInventoryStore`, `UnwiredOcrTextStore`, `UnwiredEmbeddingIndexStore`, `UnwiredIndexControlStore`), an empty `FileInventoryEnumerator`, `LocalFileSearchCoordinator`, `ResumableIndexController`, and `SearchUiViewModel` with:
     - `basePolicyProvider = { IndexScanPolicy(vaultRootPaths = emptySet()) }`
     - default `clockEpochMs = System::currentTimeMillis`
     - `isIndexStoreWired = false`

3. **`app/src/main/java/com/theperfectfilemanager/AppGraph.kt` (lines 24–56)**
   - Single manual composition root (`OD-02`, `ADR-0001`, zero Hilt).
   - Currently owns `appContext`, `encryptedDatabaseFactory`, `securityDir` (`File(appContext.noBackupFilesDir, "vault_security")`), `vaultBlobCipher`, `vaultKeyManager`, `vaultSessionController`, and `openEncryptedVaultSession(keyMaterial: DatabaseKeyMaterial): EncryptedVaultSession`.
   - Has no search coordinator, enumerator, device health provider, or `SearchUiViewModel` factory yet.

4. **`feature-search/src/main/java/com/theperfect/feature/search/SearchUiViewModel.kt` (lines 22–29, 157–204)**
   - Constructor takes `searchCoordinator`, `indexController`, `indexControlStore`, `basePolicyProvider: () -> IndexScanPolicy`, `clockEpochMs: () -> Long = System::currentTimeMillis`, and `isIndexStoreWired: Boolean = false`.
   - `startOrResumeIndexing()` (line 158) and `requestPauseIndexing()` (line 195) both early-return when `!isIndexStoreWired`.
   - `SearchUiState.isStartOrResumeEnabled` returns `isIndexStoreWired`; `SearchUiState.isPauseEnabled` returns `isIndexStoreWired && indexRunStatus == IndexRunStatus.RUNNING`.

5. **`core-search/src/main/java/com/theperfect/core/search/ResumableIndexController.kt` (lines 50–63, 74–131)**
   - Constructor takes `enumerator`, `fileInventoryStore`, `ocrTextStore`, `embeddingIndexStore`, `indexControlStore`, `deviceHealthProvider` (defaults to 100% charging / non-throttled lambda), `minBatteryPercent`, `pauseOnThermalPressure`, `onFileIndexed`, and `beforeFileCommitHook`.
   - `runOrResume(...)` and `addExcludedFolder(...)` both execute inside `withContext(Dispatchers.IO)`.

---

## 2. Source of the Four Real Stores

All four Room-backed search stores already exist in `:core-data` and are instantiated inside `EncryptedVaultSession` (`core-data/src/main/java/com/theperfect/core/data/db/EncryptedDatabaseFactory.kt`, lines 86–114):

| Store Contract (`:core-model`) | Room Implementation (`:core-data`) | Exposed Property on `EncryptedVaultSession` |
|---|---|---|
| `FileInventoryStore` | `RoomFileInventoryStore(database.indexedFileDao())` | `session.fileInventoryStore` |
| `OcrTextStore` | `RoomOcrTextStore(database.ocrTextDao())` | `session.ocrTextStore` |
| `EmbeddingIndexStore` | `RoomEmbeddingIndexStore(database.embeddingVectorDao())` | `session.embeddingIndexStore` |
| `IndexControlStore` | `RoomIndexControlStore(database.indexControlDao())` | `session.indexControlStore` |

- These four stores are backed by the single SQLCipher-encrypted `ThePerfectDatabase` (`the_perfect_vault.db`, schema v6).
- Per `ADR-0002` and `EncryptedDatabasePolicyTest`, `ThePerfectDatabase` cannot be opened without a valid 32-byte `DatabaseKeyMaterial` and must never fall back to a plaintext database.
- `EncryptedVaultSession` is opened via `AppGraph.openEncryptedVaultSession(keyMaterial)` (wired into `VaultSessionController`). Because Vault UI and unlock lifecycle wiring belong to **Item B2** (out of scope for B1), no unlocked `EncryptedVaultSession` is available at `MainActivity` cold start yet.

---

## 3. Target B1 Wiring and Sources of Collaborators

### 3.1 `AppGraph` Composition Root (`:app`)
- Add `SearchIndexStores` value holder (`fileInventoryStore`, `ocrTextStore`, `embeddingIndexStore`, `indexControlStore`) and `EncryptedVaultSession.toSearchIndexStores()` helper.
- Add pure factory `createSearchViewModel(...)` accepting the four nullable stores (`FileInventoryStore?`, `OcrTextStore?`, `EmbeddingIndexStore?`, `IndexControlStore?`) plus `enumerator`, `deviceHealthProvider`, `basePolicyProvider`, and `clockEpochMs`.
- Add `AppGraph.createSearchViewModel(session: EncryptedVaultSession? = null)` and `AppGraph.createSearchViewModel(stores: SearchIndexStores?)` delegating to that factory.
- Update `MainActivity` to create `AppGraph(applicationContext)` and obtain its `SearchUiViewModel` via `appGraph.createSearchViewModel(session = null)` until B2 supplies the unlocked `EncryptedVaultSession`.
- Keep `createUnwiredSearchViewModel()` in `AppShell.kt` as the fallback path.

### 3.2 `basePolicyProvider` (**assistant default**)
- **Source:** `defaultSearchScanPolicy(appContext)` in `AppGraph.kt` (injectable constructor parameter on `AppGraph` for deterministic tests).
- **Assistant default values:**
  - `vaultRootPaths`: excludes `File(appContext.filesDir, "vault").absolutePath`, `File(appContext.noBackupFilesDir, "vault_security").absolutePath` (matching `AppGraph.securityDir`), and `appContext.getDatabasePath("the_perfect_vault.db").parentFile?.absolutePath` (app `databases/` directory; avoids referencing `ThePerfectDatabase` directly from `:app` since `:core-data` declares Room as `implementation`).
  - `excludedFolderPaths = emptySet()` (user-excluded folders persisted in `IndexControlStore` are merged dynamically by `SearchUiViewModel` and `ResumableIndexController`).
  - `maxFileSizeBytes = IndexScanPolicy.DEFAULT_MAX_FILE_SIZE_BYTES` (50 MB, matching `docs/SEMANTIC_SEARCH_V2_PLAN.md` Section 3).

### 3.3 `clockEpochMs` (**assistant default**)
- **Source:** `System::currentTimeMillis`, exposed as an injectable constructor parameter on `AppGraph` and `createSearchViewModel(...)`.
- Matches `SearchUiViewModel`'s existing default parameter and wall-clock epoch-millisecond semantics used by `IndexedFileMetadata.indexedAtEpochMs`, `ExcludedFolderRecord.addedAtEpochMs`, and `IndexCheckpointRecord.updatedAtEpochMs`.

### 3.4 `FileInventoryEnumerator` and `StorageVolumeProvider` (**assistant default**)
- **Source:** `LocalFileInventoryEnumerator(volumeProvider = storageVolumeProvider)` in `:core-storage`.
- **Assistant default `StorageVolumeProvider`:** `AndroidStorageVolumeProvider(appContext)` added to `:core-storage` (`com.theperfect.core.storage.inventory`), with zero manifest permissions and zero network APIs:
  - API 30+ (`Build.VERSION.SDK_INT >= Build.VERSION_CODES.R`): inspects `StorageManager.storageVolumes`, mapping each volume with a non-null `directory` to `StorageVolumeDescriptor` (`INTERNAL` for primary / non-removable, `REMOVABLE_SD` for removable, `isMounted = volume.state == Environment.MEDIA_MOUNTED`).
  - API 26–29 fallback: returns the primary `Environment.getExternalStorageDirectory()` volume when `Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED` (removable SD discovery on API 26–29 is not attempted via hidden reflection).
- No new `<uses-permission>` entries are added to `AndroidManifest.xml` in B1 (`ManifestSecurityPolicyTest` enforces zero permissions in the current manifest).

### 3.5 `DeviceHealthProvider` and Embedding Providers (**assistant default**)
- `deviceHealthProvider`: defaults to `AndroidDeviceHealthProvider(appContext)` (existing zero-permission implementation in `:core-storage`), injectable into `AppGraph`.
- Embedding providers: `LocalFileSearchCoordinator` retains its default `LicenseGatedTextEmbeddingProvider()` and `LicenseGatedImageEmbeddingProvider()`, so `modelReadiness` remains `EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP` and semantic mode stays disabled (no ML model or external binary added).

---

## 4. Exact Rule for `isIndexStoreWired`

- `isIndexStoreWired = true` **if and only if** all four stores are present (`fileInventoryStore != null && ocrTextStore != null && embeddingIndexStore != null && indexControlStore != null`), such as when an open `EncryptedVaultSession` or complete `SearchIndexStores` is passed to `AppGraph.createSearchViewModel(...)`.
- If `session == null`, `stores == null`, or any single one of the four stores is `null`, `createSearchViewModel(...)` falls back to `createUnwiredSearchViewModel()` with `isIndexStoreWired = false`.
- Consequently:
  - With all four stores present: `SearchUiViewModel.startOrResumeIndexing()` executes `ResumableIndexController.runOrResume(...)` and updates UI state from the stores.
  - With any store missing (including `MainActivity` cold start before B2 Vault unlock): `SearchUiViewModel.startOrResumeIndexing()` and `requestPauseIndexing()` continue to early-return safely.

---

## 5. Verification Status & `NOT VERIFIED` Boundaries

- **JVM unit tests (sandbox):** verify wired `SearchUiViewModel` does not early-return on `startOrResumeIndexing()`, runs `LocalFileInventoryEnumerator` + `ResumableIndexController` and returns filename hits, verifies partial-store and unwired VMs still early-return, and verifies `SearchModuleNoNetworkPolicyTest` still passes with zero network references across `core-search`, `core-storage`, `core-ocr`, and `feature-search`.
- **`NOT VERIFIED` on physical Android device:** real SQLCipher (`libsqlcipher.so`) database open/search on device, real Android `StorageManager` volume listing across internal/SD storage, real `AndroidDeviceHealthProvider` battery/thermal reads, and end-to-end on-device search UI output.
