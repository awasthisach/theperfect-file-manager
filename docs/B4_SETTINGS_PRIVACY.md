# Item B4: Settings & Privacy Architecture Note

- **Base commit:** `origin/main` (`a833599`, containing B1, B2, and S2-perm)
- **Primary Sources:** `docs/DATA_MAP.md`, `docs/RETENTION_AND_DELETION_PROPOSAL.md`, and verified production source files listed below.
- **Policy Boundaries:**
  - `OD-12`: All UI copy, strings, and documentation in this item use `"search"` or `"on-device search"` only.
  - `OD-22`: Privacy policy full text, support email, and privacy policy URL belong strictly to the owner and remain explicit placeholders (`[OWNER_TODO: OD-22 ...]`).
  - Zero new permissions (`AndroidManifest.xml` retains only `MANAGE_EXTERNAL_STORAGE` under `S-2` / `OD-20`), zero network APIs, zero ML models, and zero external binaries.

---

## 1. Where Data Lives on Device (From `docs/DATA_MAP.md`, `docs/RETENTION_AND_DELETION_PROPOSAL.md`, and Code)

| Data Category | On-Device Storage Location | Protection & Retention Behavior | Leaves Device? | Code Reference |
|---|---|---|---|---|
| Encrypted Vault & On-Device Search Database | App-private `databases/the_perfect_vault.db` (Room schema v6 + SQLCipher AES-256, WAL mode, `PRAGMA foreign_keys = ON`) | Opens only with 32-byte `DatabaseKeyMaterial`; zero plaintext fallback; contains `folders`, `vault_items`, `tags`, `item_tag_cross_ref`, `indexed_files`, `ocr_text_entries`, `embedding_vectors`, `index_checkpoints`, `excluded_folders`. | Never | `core-data/src/main/java/com/theperfect/core/data/db/ThePerfectDatabase.kt` (lines 22–55), `EncryptedDatabaseFactory.kt` (lines 74–151) |
| Encrypted Vault File Blobs | App-private `filesDir/vault/*.tpvb` | Per-file AES-256-GCM authenticated encryption (`VaultBlobCipher`); excluded from on-device search index. Deleted when user deletes a vault item or uninstalls the app (no flash-wear zeroization claim per `docs/RETENTION_AND_DELETION_PROPOSAL.md` Section 1.2). | Never | `app/src/main/java/com/theperfectfilemanager/AppGraph.kt` (lines 79–81), `VaultSearchIsolationTest.kt` (lines 220–332) |
| Vault Key Envelopes & Lockout State | App-private `noBackupFilesDir/vault_security/key_envelopes.properties` and `lockout_state.properties` | Keystore KEK (auth-bound where hardware supports it) and/or passphrase KDF wrap; monotonic lockout persists across restarts; auto-wipe disabled. | Never | `app/src/main/java/com/theperfectfilemanager/AppGraph.kt` (lines 75–94) |
| App Settings Preferences (Added in B4) | App-private `noBackupFilesDir/settings/app_settings.properties` (`assistant default`) | Stores selected Vault auto-lock timeout (`1`, `5`, `15`, or `30` minutes) using atomic temp-file write + rename; excluded from cloud backup via `noBackupFilesDir` and manifest backup rules. | Never | `feature-settings/src/main/java/com/theperfect/feature/settings/SettingsPreferenceStore.kt`, `app/src/main/java/com/theperfectfilemanager/AppGraph.kt` |
| On-Device Search Index Artifacts | Stored inside encrypted `the_perfect_vault.db` (`indexed_files`, `ocr_text_entries`, `embedding_vectors`, `index_checkpoints`, `excluded_folders`) | Cleared in one action by `ResumableIndexController.deleteEntireIndex()` (deletes indexed files, OCR records, embeddings, and checkpoint) or selectively purged on `addExcludedFolder(...)`. | Never | `core-search/src/main/java/com/theperfect/core/search/ResumableIndexController.kt` (lines 74–120) |
| Android Cloud Auto Backup & Device Transfer | Disabled across all domains (`root`, `file`, `database`, `sharedpref`, `external`) | `android:allowBackup="false"`, `backup_rules.xml`, and `data_extraction_rules.xml` prevent silent OS cloud copies. | Never | `app/src/main/AndroidManifest.xml` (lines 9–11), `app/src/test/java/com/theperfectfilemanager/ManifestSecurityPolicyTest.kt` (lines 31–75) |

---

## 2. Settings Wired to Real Code (File & Line Citations)

1. **Vault Auto-Lock Timeout (`1`, `5`, `15`, `30` minutes):**
   - **Persistence (`assistant default`):** `FileSettingsPreferenceStore` (`feature-settings/.../SettingsPreferenceStore.kt`) reads/writes `vault_auto_lock_minutes` to `File(appContext.noBackupFilesDir, "settings/app_settings.properties")` configured in `AppGraph.kt`. Default is `5` minutes, matching `VaultSessionController.DEFAULT_IDLE_TIMEOUT_MS` (`feature-vault/src/main/java/com/theperfect/feature/vault/VaultSessionController.kt`, line 307).
   - **Live Session Enforcement:** `VaultSessionController` (`feature-vault/src/main/java/com/theperfect/feature/vault/VaultSessionController.kt`, lines 39–45, 179–186, 280–287) exposes `currentIdleTimeoutMs()` and `updateIdleTimeoutMs(newIdleTimeoutMs, nowElapsedMs)`. When the timeout is updated, it checks `isIdleTimedOut(nowElapsedMs)` under `stateLock` and immediately calls `lockInternal(nowElapsedMs)` (closing the active DB session and wiping `DatabaseKeyMaterial` and `VaultKeyHandle`) if current elapsed idle time already meets or exceeds the new limit.
   - **UI & ViewModel:** `SettingsUiViewModel.selectAutoLockTimeout(...)` (`feature-settings/.../SettingsUiViewModel.kt`) persists the timeout and invokes `VaultSessionController.updateIdleTimeoutMs(...)`, surfaced in `SettingsScreen` (`feature-settings/.../SettingsScreen.kt`).

2. **Delete Entire On-Device Search Index (With Confirmation Dialog):**
   - **Core Implementation:** `ResumableIndexController.deleteEntireIndex()` (`core-search/src/main/java/com/theperfect/core/search/ResumableIndexController.kt`, lines 114–120) clears pause state, calls `fileInventoryStore.deleteAll()`, `ocrTextStore.deleteAll()`, `embeddingIndexStore.deleteAll()`, and `indexControlStore.clearCheckpoint()`.
   - **UI & ViewModel:** `SettingsScreen` displays a destructive "Delete entire index" button gated by an explicit confirmation `AlertDialog`, wired through `SettingsUiViewModel.deleteEntireIndex()` to `ResumableIndexController.deleteEntireIndex()` (plus optional `SearchUiViewModel.refreshStatus()` sync in `AppShell.kt`).

3. **Folder Exclusions (List, Add, Remove):**
   - **Core Implementation:**
     - `ResumableIndexController.getExcludedFolders()` (`core-search/src/main/java/com/theperfect/core/search/ResumableIndexController.kt`, lines 103–104)
     - `ResumableIndexController.addExcludedFolder(folderPath, nowEpochMs)` (`core-search/src/main/java/com/theperfect/core/search/ResumableIndexController.kt`, lines 74–96) — persists the excluded path and purges existing indexed files, OCR records, and embeddings under that path.
     - `ResumableIndexController.removeExcludedFolder(folderPath)` (`core-search/src/main/java/com/theperfect/core/search/ResumableIndexController.kt`, lines 98–101)
   - **UI & ViewModel:** `SettingsScreen` renders the excluded folder list, an input + Add action, and per-row Remove buttons backed by `SettingsUiViewModel.refreshExcludedFolders()`, `addExcludedFolder(...)`, and `removeExcludedFolder(...)`.

4. **Privacy Screen & Navigation Wiring:**
   - **Routes:** `AppShellRoutes.SETTINGS = "settings"` (bottom navigation tab `nav_tab_settings`) and `AppShellRoutes.PRIVACY = "privacy"` (opened from Settings with back navigation) added in `app/src/main/java/com/theperfectfilemanager/AppShell.kt` without altering existing `AppShellRoutes.SEARCH`, `AppShellRoutes.VAULT`, `AppShellRoutes.START_DESTINATION`, `nav_tab_search`, or `nav_tab_vault`.
   - **Privacy Claims:** `PrivacyScreen` (`feature-settings/.../PrivacyScreen.kt`) displays ONLY test-verified facts from `docs/DATA_MAP.md` plus `OD-22` owner placeholders for policy text, support email, and URL.

---

## 3. Explicitly `NOT IMPLEMENTED` (Honest Current Status)

The following items from `docs/DATA_MAP.md` and `docs/RETENTION_AND_DELETION_PROPOSAL.md` are **NOT IMPLEMENTED** in Item B4 and are NOT exposed as active controls:

1. **Owner Privacy Policy Text, Support Email, and Privacy Policy URL (`OD-22`):** Pending owner input; shown as explicit placeholders only.
2. **Encrypted Index Store Wiring Before Vault Unlock in `MainActivity`:** `MainActivity.kt` (lines 14–16) currently initializes `searchViewModel` with `session = null` (`isIndexStoreWired = false`) until Vault unlock supplies an open `EncryptedVaultSession` to search/settings. When unwired, index-delete and folder-exclusion controls clearly indicate that the encrypted index store is not yet unlocked/wired (`assistant default`), while wired `ResumableIndexController` instances (via `AppGraph.createSettingsViewModel(stores)` or tests) execute full operations.
3. **Trash Auto-Purge Window (`OD-10`):** `docs/RETENTION_AND_DELETION_PROPOSAL.md` Section 1.1 & 2 remain a proposal awaiting owner sign-off; no auto-purge scheduler exists.
4. **Local Encrypted Backup / Restore UI (Phase 4 / SAF):** `core-backup` is not wired into Settings UI yet.
5. **Optional Google Drive Sync / OAuth Controls (`OD-09`, `OD-13`, `OD-14`):** `core-drive` is not wired into Settings UI; scheduled cloud backup does not exist; zero network permissions or calls are active.
6. **Google Play All-Files Permission Declaration (`OD-21`):** Deferred per owner decision; manifest carries `MANAGE_EXTERNAL_STORAGE` for personal use only (`S-2` / `OD-20`).
7. **Diagnostic Log Export / Crash Reporting:** Zero analytics or crash-reporting SDKs are included.

---

## 4. Engineering Defaults Chosen (`assistant default`)

1. **Preferences Storage (`assistant default`):** `FileSettingsPreferenceStore` storing `java.util.Properties` in `File(appContext.noBackupFilesDir, "settings/app_settings.properties")` via atomic temp-file write + rename (with safe fallback to `5` minutes on missing/corrupted values), keeping zero new third-party dependencies, excluding settings from cloud backup, and enabling deterministic JVM round-trip tests.
2. **Initial Auto-Lock Timeout (`assistant default`):** `VaultAutoLockTimeout.FIVE_MINUTES` (`5` minutes = `300_000L` ms), matching `VaultSessionController.DEFAULT_IDLE_TIMEOUT_MS`.
3. **Navigation Structure (`assistant default`):** `Settings` added as a third bottom-bar destination (`AppShellRoutes.SETTINGS = "settings"`, `nav_tab_settings`), with `Privacy` as a secondary route (`AppShellRoutes.PRIVACY = "privacy"`) navigated from Settings via top-bar back button so `SEARCH` and `VAULT` routes and test tags remain completely unchanged.
4. **Unwired Index Maintenance State (`assistant default`):** When `isIndexStoreWired == false` (no open encrypted DB session wired yet), Settings shows an honest notice and disables index-delete / exclusion mutations rather than pretending to delete or persist to no-op stores; when wired (`isIndexStoreWired == true`), all mutations execute directly through `ResumableIndexController`.

---

## 5. `NOT VERIFIED` on Physical Device

- Persistence of app-private settings (`app_settings.properties`) across an actual Android process kill / reboot on physical hardware.
- Real-time wall/monotonic Vault auto-lock timing (`SystemClock.elapsedRealtime()`) across screen sleep and app backgrounding on physical Android hardware.
- End-to-end visual rendering and TalkBack traversal of `SettingsScreen` and `PrivacyScreen` on a physical device.
