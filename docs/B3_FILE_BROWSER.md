# File Browser, SAF/MediaStore Navigation, and Staged Import/Export Design (Item B3)

- **Status:** Design Note Only (no code changes made; no commit; no push)
- **Scope (`OD-04`):** Storage Access Framework (SAF) and MediaStore **only**. **Zero** direct file-path (`java.io.File`) external storage access; **zero** `MANAGE_EXTERNAL_STORAGE` permission.
- **Target Modules:** `core-model`, `core-storage`, `feature-browser`, `app` (navigation shell + `AppGraph` wiring)
- **SDK Range (`OD-16`, `app/build.gradle.kts:14-15`):** `minSdk = 26` (Android 8.0) .. `targetSdk = 36`

---

## 1. Current Manifest, Permissions & Module State (Verified From Code)

### 1.1 Manifest & Permissions

1. **`app/src/main/AndroidManifest.xml:1-28`:**
   - Declares **zero `<uses-permission>` elements**.
   - Backup hardening: `android:allowBackup="false"` (line 6), `android:dataExtractionRules="@xml/data_extraction_rules"` (line 7), `android:fullBackupContent="@xml/backup_rules"` (line 8).
   - Single exported launcher activity `.MainActivity` (lines 14–24).
2. **`core-ocr/src/main/AndroidManifest.xml:1-18`:**
   - Explicitly removes transitive `android.permission.INTERNET` (lines 10–12) and `android.permission.ACCESS_NETWORK_STATE` (lines 13–15) via `tools:node="remove"` so the merged APK carries zero permissions.
3. **`app/src/test/java/com/theperfectfilemanager/ManifestSecurityPolicyTest.kt:38-43`:**
   - `staticCheck_manifest_declaresZeroPermissionsInPhase1` strictly asserts `uses-permission` count == `0`.
4. **`docs/PERMISSIONS.md:3, 9, 21, 24` & `docs/OWNER_DECISIONS.md:15, 23`:**
   - `OD-04` (`OWNER_DECISIONS.md:15`) requires **SAF and MediaStore only** and forbids `MANAGE_EXTERNAL_STORAGE` in Phase 3.
   - `PERMISSIONS.md:24` currently lists `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, and `READ_MEDIA_AUDIO` as prohibited where zero-permission Photo Picker / SAF suffice.
   - **Important Android Scoped Storage / MediaStore boundary:**
     - **SAF** (`ACTION_OPEN_DOCUMENT_TREE`, `ACTION_OPEN_DOCUMENT`, `ACTION_CREATE_DOCUMENT`) and **Android Photo Picker** (`ActivityResultContracts.PickVisualMedia`) require **0 manifest or runtime permissions**.
     - **MediaStore** on Android 10+ (API 29+) with **0 permissions** only returns media rows **owned/created by this app itself**. Listing photos/videos/audio created by *other* apps via MediaStore requires `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO` / `READ_MEDIA_AUDIO` (API 33+, plus `READ_MEDIA_VISUAL_USER_SELECTED` API 34+) and `READ_EXTERNAL_STORAGE` with `android:maxSdkVersion="32"` (API 26–32). Because adding any `<uses-permission>` conflicts with `PERMISSIONS.md:24` and `ManifestSecurityPolicyTest.kt:39-43` (and Google Play permission minimization rules), B3 defaults to **0 permissions** unless the owner explicitly approves adding read-media permissions.

### 1.2 Existing Feature & Storage Modules

1. **`feature-browser/`:**
   - `feature-browser/build.gradle.kts:1-30`: Android library module (`com.theperfect.feature.browser`), depends on `:core-model` and `:core-storage`. Compose plugin and coroutines are not yet enabled in this module.
   - **Zero production Kotlin files** exist under `feature-browser/src/main/`.
   - Only one skeleton test exists: `feature-browser/src/test/java/com/theperfect/feature/browser/FeatureBrowserSkeletonTest.kt:1-12`.
   - `:app` already declares `implementation(project(":feature-browser"))` (`app/build.gradle.kts:83`), but `app/src/main/java/com/theperfectfilemanager/AppShell.kt:61-82` only defines two bottom-nav routes: `SEARCH` (`"search"`) and `VAULT` (`"vault"`). There is no `BROWSER` route yet.
2. **`core-storage/`:**
   - `core-storage/build.gradle.kts:1-29`: Android library module (`com.theperfect.core.storage`), depends on `:core-model`.
   - Existing production files (all from Phase S1 search/health infrastructure):
     - `core-storage/src/main/java/com/theperfect/core/storage/health/AndroidDeviceHealthProvider.kt`
     - `core-storage/src/main/java/com/theperfect/core/storage/inventory/AndroidStorageVolumeProvider.kt:1-74`
     - `core-storage/src/main/java/com/theperfect/core/storage/inventory/LocalFileInventoryEnumerator.kt:1-283` (direct `java.io.File` walk for Phase S1 indexer — **must NOT be reused by B3 browser**).
   - **Zero SAF (`DocumentsContract` / persisted tree URI) or MediaStore (`ContentResolver`) classes exist yet.**
3. **Dependencies (`gradle/libs.versions.toml:1-49`):**
   - `androidx.documentfile` is **not** in the version catalog. Using framework `android.provider.DocumentsContract` directly (available since API 19/21, well below `minSdk 26`) avoids adding a new dependency and avoids `DocumentFile`'s per-attribute IPC query overhead.

---

## 2. Proposed Navigation: SAF (`ACTION_OPEN_DOCUMENT_TREE`) & MediaStore

All browser access goes strictly through `ContentResolver` and opaque `content://` URIs. Direct filesystem paths (`java.io.File`, `/storage/emulated/0/...`, `MediaStore.MediaColumns.DATA`) are **never** queried, constructed, or opened for external browsing.

### 2.1 App Shell & Browser Root Structure

- **App Navigation (`AppShell.kt` — assistant default):** Add a third bottom-navigation tab `BROWSER` (`route = "browser"`) alongside existing `SEARCH` and `VAULT` tabs without altering `SEARCH` or `VAULT` route IDs or test tags.
- **Browser Home (Root Picker Hub):**
  1. **Granted Folders (SAF Trees):** Lists user-granted folders persisted via `ACTION_OPEN_DOCUMENT_TREE`.
     - Primary action: **"Add Folder"** -> launches `ActivityResultContracts.OpenDocumentTree()`.
     - On grant result: call `contentResolver.takePersistableUriPermission(treeUri, grantedFlags)` (`FLAG_GRANT_READ_URI_PERMISSION`, plus `FLAG_GRANT_WRITE_URI_PERMISSION` if write flag was granted), save root metadata (URI string, derived label, granted timestamp) in an app-private store, and display it in the root list.
     - Per-root action: **"Disconnect Folder"** -> calls `contentResolver.releasePersistableUriPermission(...)` and removes root metadata.
     - Startup reconciliation: cross-check saved roots against `contentResolver.persistedUriPermissions` and mark/prune revoked grants honestly (never assume a previously saved URI is still valid).
  2. **Media Collections (MediaStore / Photo Picker):**
     - Virtual categories: **Images**, **Videos**, **Audio**, and **Downloads** (`MediaStore.Downloads.EXTERNAL_CONTENT_URI` on API 29+; SAF fallback message on API 26–28).
     - In **0-permission mode (assistant default)**: queries show app-created MediaStore entries only, and provide zero-permission **"Pick Photos / Videos"** (`ActivityResultContracts.PickVisualMedia` / `PickMultipleVisualMedia`) and **"Pick Any File"** (`ActivityResultContracts.OpenDocument`) shortcuts for one-off import.
     - In **permission-backed MediaStore mode (only if owner approves `READ_MEDIA_*` / `READ_EXTERNAL_STORAGE maxSdk=32`)**: queries list read-only device media collections with explicit runtime permission handling and graceful denied-state UI.
  3. **Vault Section (Conditional — see Section 4):** Hidden by default; never shown when Vault is locked.

### 2.2 SAF Folder Tree Traversal (`DocumentsContract`)

- **Single-query directory listing:** For a granted `treeUri` and current `folderDocumentId` (initially `DocumentsContract.getTreeDocumentId(treeUri)`):
  - Build children URI with `DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folderDocumentId)`.
  - Query `ContentResolver` on `Dispatchers.IO` with a strict minimal projection:
    - `Document.COLUMN_DOCUMENT_ID`
    - `Document.COLUMN_DISPLAY_NAME`
    - `Document.COLUMN_MIME_TYPE`
    - `Document.COLUMN_SIZE`
    - `Document.COLUMN_LAST_MODIFIED`
    - `Document.COLUMN_FLAGS`
  - Construct each child's item URI with `DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocumentId)`.
- **Breadcrumb Stack & Back Handling:**
  - Maintain `breadcrumbs: List<BrowserBreadcrumb(documentId, displayName)>` in `BrowserUiViewModel`.
  - Tapping a directory (`mimeType == DocumentsContract.Document.MIME_TYPE_DIR`) pushes its `(documentId, displayName)` onto the stack and loads its children.
  - Tapping an ancestor breadcrumb pops back to that depth; system Back (`BackHandler`) pops one folder level before leaving the Browser root.
  - Cycle & escape guard: reject any navigation target whose `treeUri` is not in the currently active persisted grants, and ignore duplicate consecutive pushes of the same `documentId`.

### 2.3 MediaStore Collection Querying

- Query strictly via `ContentResolver.query` on `Dispatchers.IO` using collection `EXTERNAL_CONTENT_URI` and a fixed safe projection (never requesting `MediaStore.MediaColumns.DATA`):
  - `_ID` -> built into content URI via `ContentUris.withAppendedId(collectionUri, id)`
  - `DISPLAY_NAME`
  - `MIME_TYPE`
  - `SIZE`
  - `DATE_MODIFIED` (converted from Unix **seconds** to milliseconds: `dateModifiedSec * 1000L`)
  - `RELATIVE_PATH` (API 29+ only, display subtitle only — never treated as a `File` path)
- Sort order passed via SQL `Bundle` (`QUERY_ARG_SORT_COLUMNS` / `QUERY_ARG_SORT_DIRECTION` on API 26+) or deterministic in-memory fallback when providers ignore sort args.

### 2.4 Unified Entry Metadata & Sorting

**Domain Model (`core-model` — `BrowserEntry`):**
- `uriString: String` (opaque `content://` URI; never logged at info level or in release builds)
- `source: BrowserSource` (`SAF_TREE`, `MEDIA_STORE`, `VAULT_UNLOCKED`)
- `treeUriString: String?` (for SAF authority/tree validation)
- `documentId: String?` (for SAF child navigation)
- `displayName: String`
- `mimeType: String`
- `isDirectory: Boolean`
- `sizeBytes: Long?` (`null` when provider reports unknown size or for directories)
- `lastModifiedEpochMs: Long?` (`null` when provider reports `0` or `null`)
- `canWrite: Boolean` / `canDelete: Boolean` (derived from SAF `COLUMN_FLAGS`, `false` for read-only views)
- `isVirtualDocument: Boolean` (`FLAG_VIRTUAL_DOCUMENT` on API 24+; flagged honestly because virtual documents cannot be raw-streamed with `openInputStream`)

**Sorting (`BrowserSortSpec` — assistant default):**
- **Fields:** `NAME`, `DATE_MODIFIED`, `SIZE`, `TYPE` (MIME / extension).
- **Direction:** `ASCENDING`, `DESCENDING`.
- **Folders-first rule (assistant default):** Directories always appear before regular files in all sort modes.
- **Deterministic tie-breaker:** Case-insensitive `displayName` (`Locale.ROOT`), then `uriString`, preventing list jitter on recomposition.
- **Large-folder safety:** Cursor iteration runs on `Dispatchers.IO` with cooperative cancellation (`ensureActive()`) and chunked/paged emission so large folders do not block the UI thread.

---

## 3. Staged Import & Export Flows (`REQ-P3-02`)

No transfer writes directly to a final Vault blob path or final destination path. Every import and export passes through an app-private staging directory and verification gate first.

### 3.1 Staged Import Flow (SAF / MediaStore -> Staging -> Verify -> Vault or SAF Target)

```text
Source content:// URI (SAF / MediaStore / Photo Picker)
  │
  ▼ 1. Validate URI (content:// scheme, non-directory, non-virtual, granted authority)
  │
  ▼ 2. Stream copy (64 KiB chunks, Dispatchers.IO, cancellable)
  │    ──► appContext.cacheDir/import_staging/<uuid>.stage
  │    ──► simultaneously compute SHA-256 + copiedBytes + usableSpace check
  │
  ▼ 3. Verify staged file
  │    ──► stagedFile.length() == copiedBytes
  │    ──► if provider reported expectedSizeBytes > 0, verify copiedBytes == expectedSizeBytes
  │    ──► sanitize displayName (for metadata only; never used as disk path)
  │
  ▼ 4. Commit to destination
  │    ├── Destination = Vault (requires unlocked session):
  │    │     a) Encrypt stagedFile -> vaultBlobsDir/.<itemId>.vblob.tmp
  │    │        (uses streaming encryptFile once A3 lands; enforces explicit size cap if v1 in-memory cipher is active)
  │    │     b) Atomic move -> vaultBlobsDir/<itemId>.vblob (moveFileAtomicallyWithFallback)
  │    │     c) Upsert VaultItemRecord (sizeBytes, contentSha256, storageRelativePath) in encrypted Room
  │    │     d) If Room upsert fails -> compensating delete of vaultBlobsDir/<itemId>.vblob
  │    │
  │    └── Destination = Granted SAF Tree:
  │          a) Create document via DocumentsContract.createDocument(targetTreeUri, mimeType, safeName)
  │          b) Stream stagedFile -> openOutputStream(createdUri, "wt")
  │          c) On failure -> best-effort DocumentsContract.deleteDocument(createdUri)
  │
  ▼ 5. Mandatory cleanup (finally)
       ──► ALWAYS delete import_staging/<uuid>.stage (on success, error, or cancellation)
```

- **Duplicate handling (`REQ-P3-03`):** If an import into Vault matches an existing `VaultItemRecord.contentSha256`, surface an informational duplicate notice and require explicit user choice (Keep Both / Cancel). Never auto-delete or auto-select existing files.
- **Crash recovery:** On app startup (and Vault lock), sweep and delete any orphaned files in `cacheDir/import_staging/` and `cacheDir/export_staging/`.
- **Dependency note on Item A3:** Until A3 (`VaultBlobCipher` streaming v2) is implemented, importing into Vault must enforce an explicit temporary file-size guard (assistant default: `10 MB` cap while single-shot `encryptBytes` is used) and show a clear error rather than risking `OutOfMemoryError`. Once A3 lands, Vault import switches directly to streaming `encryptFile(...)`.

### 3.2 Staged Export Flow (Vault / Browser -> Staging -> Verify -> SAF `ACTION_CREATE_DOCUMENT`)

```text
User taps "Export" on Vault item (unlocked) or Browser item
  │
  ▼ 1. If exporting from Vault -> explicit warning dialog ("Exported copy leaves encrypted Vault as plaintext")
  │
  ▼ 2. Launch SAF ActivityResultContracts.CreateDocument(mimeType) with sanitized displayName
  │    ──► user chooses destination folder & filename (0 storage permissions required)
  │
  ▼ 3. Validate returned destination content:// URI
  │
  ▼ 4. Stage & Verify first (before opening destination OutputStream)
  │    ├── Source = Vault:
  │    │     a) VaultBlobCipher.decryptFileVerified(...) -> cacheDir/export_staging/<uuid>.stage
  │    │        (atomic AEAD verification; throws VaultTamperException with zero staged output on tamper)
  │    │     b) Verify staged file SHA-256 == VaultItemRecord.contentSha256
  │    └── Source = SAF / MediaStore:
  │          a) Stream copy -> cacheDir/export_staging/<uuid>.stage + byte-count verification
  │
  ▼ 5. Stream verified stagedFile -> contentResolver.openOutputStream(destUri, "wt") (64 KiB chunks, Dispatchers.IO)
  │    ──► On write failure / cancellation: attempt DocumentsContract.deleteDocument(destUri) and report failure
  │
  ▼ 6. Mandatory cleanup (finally)
       ──► ALWAYS delete export_staging/<uuid>.stage (and purge export_staging on Vault lock)
```

---

## 4. Vault Content Visibility in the File Browser (`assistant default`)

- **Assistant default:** Vault contents **do NOT appear** in the File Browser by default, and **never** appear while the Vault is locked.
- **Hard isolation rules:**
  1. App-private vault directories (`filesDir/vault`, `noBackupFilesDir/vault_security`, `databases/the_perfect_vault.db*`) are never listed by SAF or MediaStore browser queries. Any SAF URI resolving to app-private storage or `.vblob` artifacts is rejected.
  2. While `VaultSessionController.state` is `Locked` or `NotInitialized`, the browser displays **zero** vault metadata, counts, or filenames.
  3. Only when the Vault is **explicitly unlocked** may the user access vault items via a clearly labeled **"Unlocked Vault"** section (or the dedicated Vault tab), backed by `VaultCatalogRepository` rather than filesystem browsing.
  4. The moment the Vault locks (manual lock or inactivity timeout), any unlocked vault list held in `BrowserUiViewModel` is cleared immediately (`emptyList()`), and any active vault export/import staging directory is purged.
  5. Consistent with Item B2 (`VaultSearchIsolationTest`), vault items remain strictly excluded from search indexing.

---

## 5. Test Plan (JVM Unit Tests — `:core-storage` & `:feature-browser`)

All domain/data logic is placed behind injectable interfaces (`SafUriValidator`, `SafDocumentGateway`, `MediaStoreGateway`, `StagedImportExportCoordinator`, `VaultCatalogPort`) so tests run deterministically via `./gradlew :core-storage:testDebugUnitTest :feature-browser:testDebugUnitTest` without requiring an emulator or Robolectric filesystem hacks.

### 5.1 SAF URI Validation Tests (`SafUriValidatorTest`)
- Accept valid `content://` tree and document URIs matching an active persisted grant.
- Reject `file://`, `http://`, `https://`, blank, malformed, and raw filesystem paths (`/storage/emulated/0/...`).
- Reject document URIs whose authority or tree prefix does not match any active persisted tree grant (URI-escape / authority-confusion protection).
- Reject directory MIME type (`vnd.android.document/directory`) and `FLAG_VIRTUAL_DOCUMENT` on raw-stream file import with explicit typed errors.
- Sanitize hostile `displayName` strings (`../../secret.txt`, `foo/bar\u0000.pdf`, `.`, `..`, blank -> safe fallback name).
- Prune revoked grants when a stored root URI is missing from `persistedUriPermissions`.

### 5.2 Fake MediaStore Query Tests (`MediaStoreBrowserRepositoryTest`)
- Use a deterministic `FakeMediaStoreGateway` supplying Images, Videos, Audio, and Downloads rows.
- Verify projection constants **never** include `MediaStore.MediaColumns.DATA`.
- Verify `DATE_MODIFIED` seconds-to-milliseconds conversion, nullable `SIZE` handling, and empty-collection handling.
- Verify sorting across all keys (`NAME`, `DATE_MODIFIED`, `SIZE`, `TYPE`) in both `ASCENDING` and `DESCENDING` order with deterministic tie-breaking and folders-first ordering (for mixed SAF views).
- Verify `SecurityException` (revoked/denied permission) returns a typed permission-denied UI state without crashing.
- Verify zero-permission mode returns app-owned items cleanly without attempting restricted queries.

### 5.3 Staged Import & Rollback Tests (`StagedImportExportCoordinatorTest`)
- **Import happy path (to Vault):** fake SAF stream -> staging file -> SHA-256 + byte-count match -> encrypted blob committed -> Room record inserted -> staging file deleted -> blob decrypts to original bytes.
- **Rollback 1 — Mid-stream `IOException`:** staging file deleted, zero vault blob created, zero Room row inserted.
- **Rollback 2 — Truncated stream / size mismatch:** provider declares 8,192 bytes but stream ends at 4,096 bytes -> import rejected, staging file deleted, zero vault blob, zero Room row.
- **Rollback 3 — Vault locked or cipher failure:** staging file deleted, zero vault blob, zero Room row.
- **Rollback 4 — Room DB upsert failure after blob write:** compensating rollback deletes newly committed `.vblob` file AND staging file -> zero orphaned encrypted blobs left on disk.
- **Rollback 5 — Coroutine cancellation mid-copy:** staging file deleted, zero vault blob, zero Room row.
- **Export happy path (from Vault):** encrypted blob -> `decryptFileVerified` to staging -> SHA-256 match -> fake SAF `OutputStream` receives exact bytes -> staging file deleted.
- **Export tamper failure:** 1-bit flipped vault blob -> throws `VaultTamperException`, zero bytes written to SAF `OutputStream`, staging file deleted.
- **Export write failure:** fake SAF `OutputStream` throws mid-write -> invokes best-effort `deleteDocument(destUri)`, deletes staging file, returns failure.
- **Startup & lock orphan cleanup:** leftover files in `import_staging/` and `export_staging/` are removed completely.

### 5.4 Vault Visibility Isolation Tests (`BrowserUiViewModelTest`)
- When Vault is locked, browser state exposes zero vault items.
- When Vault is unlocked, explicit vault view lists items; upon locking, browser immediately clears vault items and cancels/cleans pending vault export staging.
- Breadcrumb push/pop and `BackHandler` navigation never leak out of the active SAF tree root.

---

## 6. `NOT VERIFIED` List (Requires Physical Android Hardware — Phase 8)

The following behaviors **cannot** be proven by JVM unit tests or fakes and MUST remain marked `NOT VERIFIED` until executed on real Android devices:

1. **System SAF Picker UI & Grant Persistence Across Reboots:**
   - Real `ACTION_OPEN_DOCUMENT_TREE`, `ACTION_OPEN_DOCUMENT`, and `ACTION_CREATE_DOCUMENT` dialogs, persistable URI permission survival across app kill and device reboot, and system revocation when the user clears permissions or deletes the granted folder.
2. **Removable SD Cards & USB OTG Volumes:**
   - Mounting/unmounting or physically ejecting an SD card during folder navigation or mid-transfer, OEM `ExternalStorageProvider` document ID formats, and FAT32/exFAT filename rules and 4 GiB single-file limit.
3. **Android OS Version Differences (`minSdk 26` .. `targetSdk 36`):**
   - **API 26–28 (Android 8–9):** Absence of `MediaStore.Downloads`, legacy MediaStore behavior, and older DocumentsUI tree picker UX.
   - **API 29 (Android 10):** Scoped Storage introduction (`RELATIVE_PATH`, `IS_PENDING`).
   - **API 30+ (Android 11+):** System restrictions blocking `ACTION_OPEN_DOCUMENT_TREE` on internal storage root, `Download` root, `Android/data`, and `Android/obb`.
   - **API 33+ (Android 13+):** Granular `READ_MEDIA_*` permissions vs zero-permission Android Photo Picker (`PickVisualMedia`).
   - **API 34+ (Android 14+):** `READ_MEDIA_VISUAL_USER_SELECTED` partial-access grant and re-selection flow.
4. **OEM & Third-Party Document Provider Quirks:**
   - Providers returning `null` for `COLUMN_SIZE` or `COLUMN_LAST_MODIFIED`, virtual documents (`FLAG_VIRTUAL_DOCUMENT`), or providers that ignore `DocumentsContract.deleteDocument` after a failed export.
5. **Real-Device Performance & Memory:**
   - Scrolling and sorting latency in SAF folders with 10,000+ entries and memory/thermal behavior on large (100 MB+) staged imports and exports.
