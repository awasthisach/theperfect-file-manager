# Item B2: Vault UI & Encrypted Flow Design Note

- **Base:** post-B1 `main`
- **Scope:** Replace `vault_placeholder_screen` in `:app` with a real Vault flow (passphrase setup, unlock, persisted lockout display/enforcement, Room `VaultItemEntity` item list via `VaultCatalogRepository`, AES-256-GCM encrypted blobs via `VaultBlobCipher`, and manual/idle lock). Zero network calls; search modules untouched except verifying that vault contents never appear in search results.

---

## 1. Existing Implementation Observed Before B2

1. **`VaultKeyManager` (`core-security/src/main/java/com/theperfect/core/security/VaultKeyManager.kt`, lines 193–415)**
   - Wraps a random 32-byte Master DEK via `KeystoreKekProvider` (auth-bound Android Keystore) and/or `PassphraseKeyWrapper` (`PBKDF2WithHmacSHA256`, 600,000 default iterations, 16-byte random salt, AES-256-GCM wrap).
   - `FileVaultKeyEnvelopeStore` (lines 33–122) persists only wrapped DEK envelopes atomically via temp file + `moveFileAtomicallyWithFallback` (`key_envelopes.properties` under `noBackupFilesDir/vault_security`). Never stores plaintext keys.
   - `initializeWithPassphraseOnly(passphrase: CharArray)` (lines 251–267) validates passphrase strength via `PassphrasePolicy.validate(...)`, wraps the DEK, writes the envelope, resets lockout, and wipes `masterDek` and `passphrase` in `finally`.
   - `unlockWithPassphrase(passphrase: CharArray, nowElapsedMs)` (lines 324–367) checks `lockoutController.currentStatus(nowElapsedMs)` before attempting decryption; rejects locked-out attempts with `VaultUnlockOutcome.LockedOut`; records failed attempts on `VaultPassphraseMismatchException` and returns `InvalidCredentials` or `LockedOut`; resets lockout on success; wipes `passphrase` and `masterDek` in `finally`.
   - `VaultKeyHandle` (lines 129–182) derives independent 32-byte SQLCipher DB and file-blob subkeys via `VaultSubkeyDeriver` (RFC 5869 HKDF-SHA256) and zeroes all arrays on `wipe()` / `close()`.

2. **`PassphrasePolicy` (`core-security/src/main/java/com/theperfect/core/security/PassphrasePolicy.kt`, lines 21–95)**
   - Enforced on setup/rotation only (never on unlock):
     - Rejects blank/whitespace (`PASSPHRASE_BLANK`)
     - Rejects digits-only PINs including 4–6 digit PINs (`DIGITS_ONLY_PIN_FORBIDDEN`, `OD-05`)
     - Minimum 12 characters (`MIN_PASSPHRASE_LENGTH = 12`, `PASSPHRASE_TOO_SHORT`)
     - At least 4 distinct characters (`MIN_DISTINCT_CHARS = 4`, `PASSPHRASE_LOW_VARIETY`)
     - No single character > 50% of total length (`PASSPHRASE_EXCESSIVE_REPETITION`)
     - No 3+ consecutive ascending or descending characters (`PASSPHRASE_SEQUENTIAL_CHARS`)

3. **`PersistedVaultLockoutController` & `FileLockoutStateStore` (`core-security/src/main/java/com/theperfect/core/security/VaultLockoutController.kt`, lines 26–205)**
   - Atomically persists `failed_attempts`, `lock_start_elapsed_ms`, and `lock_duration_ms` to `noBackupFilesDir/vault_security/lockout_state.properties`.
   - Monotonic `SystemClock.elapsedRealtime()` clock prevents wall-clock rollback bypass; reboot (`nowElapsedMs < lockStartElapsedMs`) conservatively re-applies `lockDurationMs` from `nowElapsedMs`.
   - Exponential backoff schedule: attempts 1–4 = 0 ms cooldown, 5 = 30 s, 6 = 60 s, 7 = 120 s, 8 = 300 s, 9 = 900 s, 10+ = 1,800 s (30 min cap). `autoWipeEnabled = false`.

4. **`VaultBlobCipher` (`core-security/src/main/java/com/theperfect/core/security/VaultBlobCipher.kt`, lines 65–176)**
   - Authenticated AES-256-GCM encryption: header `"TPVB"` (4 bytes) + version `0x01` (1 byte) + fresh 12-byte random IV; AAD binds `header|blobId` to prevent blob-swap tampering.
   - `encryptBytes(blobKey, blobId, plaintext)` and `decryptBytes(blobKey, blobId, encryptedPayload)` throw `VaultTamperException` on truncation, invalid magic/version, or `AEADBadTagException` with zero partial output.

5. **`VaultSessionController<S : Closeable>` (`feature-vault/src/main/java/com/theperfect/feature/vault/VaultSessionController.kt`, lines 36–309)**
   - Exposes `state: StateFlow<VaultState>` (`Uninitialized`, `Locked`, `Unlocked`, `RecoveryRequired`).
   - Opens `EncryptedVaultSession` on setup/unlock via `VaultDatabaseSessionOpener`, enforces 5-minute monotonic idle timeout (`DEFAULT_IDLE_TIMEOUT_MS = 300_000L`), gates access via `withUnlockedSession` and `withUnlockedFileBlobKey` (wipes copied blob key in `finally`), and closes the DB session + wipes `DatabaseKeyMaterial` and `VaultKeyHandle` on `lock()` / `close()`.
   - `:feature-vault` (`feature-vault/build.gradle.kts`) depends on `:core-model`, `:core-security`, `:core-data`, and `kotlinx-coroutines-core` (no Compose plugin or UI dependencies).

6. **`VaultItemEntity`, `FolderEntity`, `RoomVaultCatalogRepository`, and `EncryptedVaultSession`**
   - `VaultItemEntity` (`core-data/src/main/java/com/theperfect/core/data/entity/VaultItemEntity.kt`, lines 9–49): table `vault_items` with columns `id`, `folder_id` (FK -> `folders.id` with `ON DELETE CASCADE`, enforced by `ForeignKeyEnforcementCallback` running `PRAGMA foreign_keys = ON`), `display_name`, `mime_type`, `size_bytes`, `content_sha256`, `storage_relative_path`, `created_at_epoch_ms`, `updated_at_epoch_ms`, `is_trashed`, `trashed_at_epoch_ms`.
   - `RoomVaultCatalogRepository` (`core-data/src/main/java/com/theperfect/core/data/repository/RoomVaultCatalogRepository.kt`, lines 17–70): implements `:core-model`'s `VaultCatalogRepository` (`observeFolders`, `observeItemsInFolder`, `upsertFolder`, `upsertItem`, `deleteItem`, etc.).
   - `EncryptedVaultSession` (`core-data/src/main/java/com/theperfect/core/data/db/EncryptedDatabaseFactory.kt`, lines 86–114): exposes `catalogRepository: VaultCatalogRepository` so `:feature-vault` and `:app` never reference Room entities or `ThePerfectDatabase` directly (`ADR-0002`).

7. **Current Placeholder Screen & Composition Root**
   - `AppGraph` (`app/src/main/java/com/theperfectfilemanager/AppGraph.kt`, lines 58–121) already instantiates `vaultBlobCipher`, `vaultKeyManager`, `vaultSessionController`, and `defaultSearchScanPolicy(appContext)` excluding `File(appContext.filesDir, "vault")`, `File(appContext.noBackupFilesDir, "vault_security")`, and the SQLCipher `databases/` directory.
   - `AppShell.kt` (`app/src/main/java/com/theperfectfilemanager/AppShell.kt`, lines 157–208) currently renders `VaultPlaceholderDestination()` (`testTag("vault_placeholder_screen")`) and toggles `WindowManager.LayoutParams.FLAG_SECURE` via `DisposableEffect` while the Vault tab is active.

---

## 2. Target Vault Flow Map

```
[App enters Vault tab]
   │  (FLAG_SECURE enabled; refreshState() checks envelopes, lockout, idle timeout)
   ▼
┌──────────────────────────────────────────────────────────────────────┐
│ VaultState.Uninitialized                                             │
│  - Setup Passphrase + Confirm Passphrase (masked, no logging)        │
│  - Submit -> wipes input buffers -> PassphrasePolicy.validate()      │
│  - On WeakPassphrase / Mismatch -> stay Uninitialized + show error   │
│  - On Success -> initializeWithPassphraseOnly() on Dispatchers.IO    │
│    -> open EncryptedVaultSession -> ensure root folder -> Unlocked   │
└──────────────────────────────────────────────────────────────────────┘
   │
   ▼
┌──────────────────────────────────────────────────────────────────────┐
│ VaultState.Unlocked                                                  │
│  - Observes VaultCatalogRepository.observeItemsInFolder("vault-root")│
│  - Displays Room-backed VaultItemRecord list                         │
│  - Add Encrypted Note:                                               │
│      1. Encrypt UTF-8 bytes via VaultBlobCipher.encryptBytes()       │
│         inside withUnlockedFileBlobKey()                             │
│      2. Atomic write (tmp + move) to filesDir/vault/<itemId>.tpvb    │
│      3. Upsert VaultItemRecord (with plaintext SHA-256) in Room      │
│         (deletes orphan blob if DB upsert fails)                     │
│  - Open Item:                                                        │
│      1. Verify storageRelativePath stays inside vaultBlobsDir        │
│      2. Decrypt via VaultBlobCipher.decryptBytes()                   │
│      3. Show in-memory preview dialog; catch VaultTamperException    │
│  - Delete Item: delete DB row + delete encrypted blob file           │
│  - Lock / Idle Timeout / Activity Destroy:                           │
│      1. Immediately cancel Flow collector & clear items + preview    │
│      2. sessionController.lock() -> closes DB + wipes keys -> Locked │
└──────────────────────────────────────────────────────────────────────┘
   │ (Lock / App Restart)
   ▼
┌──────────────────────────────────────────────────────────────────────┐
│ VaultState.Locked(hasKeystoreWrap, hasPassphraseWrap, lockoutStatus) │
│  - Shows ZERO vault items or previews                                │
│  - Displays persisted lockoutStatus (failedAttempts, cooldown)       │
│  - Submit Passphrase -> wipes input -> unlockWithPassphrase() on IO  │
│    - Success -> Unlocked (resets persisted lockout)                  │
│    - InvalidCredentials -> stays Locked, persisted attempts +1       │
│    - LockedOut -> stays Locked, inputs disabled until cooldown ends  │
│    - KeyPermanentlyInvalidated / HardwareLockout -> show error       │
└──────────────────────────────────────────────────────────────────────┘

┌──────────────────────────────────────────────────────────────────────┐
│ VaultState.RecoveryRequired(reason)                                  │
│  - Honest recovery status message; zero vault items shown            │
└──────────────────────────────────────────────────────────────────────┘
```

---

## 3. Vault Exclusion From Search

- Search modules (`core-search`, `core-storage`, `core-ocr`, `feature-search`) are **not modified** in B2.
- Isolation holds on two independent layers:
  1. **Filesystem enumeration:** `defaultSearchScanPolicy(appContext)` in `AppGraph.kt` passes `File(appContext.filesDir, "vault").absolutePath`, `File(appContext.noBackupFilesDir, "vault_security").absolutePath`, and the SQLCipher `databases/` parent directory into `IndexScanPolicy.vaultRootPaths`. `LocalFileInventoryEnumerator` skips all files inside `vaultRootPaths`, so encrypted `.tpvb` blobs, key envelopes, lockout state, and `the_perfect_vault.db*` are never indexed.
  2. **Database tables:** `VaultItemEntity` lives in `vault_items` (read only by `VaultCatalogRepository` while unlocked), completely separate from `indexed_files`, `ocr_text`, and `embedding_vectors` queried by `LocalFileSearchCoordinator`.

---

## 4. Engineering Defaults (**assistant default**)

1. **Passphrase-only setup & unlock UI in B2 (`assistant default`):** `VaultKeyManager` supports both Keystore auth-bound and passphrase KDF envelopes. B2 wires passphrase setup and unlock first because `BiometricPrompt` and hardware-backed Android Keystore TEE/StrongBox cannot be verified in the headless sandbox (`NOT VERIFIED`).
2. **Pure-Kotlin `VaultUiViewModel` in `:feature-vault` + Compose `VaultScreen` in `:app` (`assistant default`):** `:feature-vault` intentionally has no Compose plugin or dependencies; keeping `VaultUiState` and `VaultUiViewModel<S : Closeable>` in `:feature-vault` keeps Gradle dependencies untouched and enables fast JVM unit tests in `:feature-vault:testDebugUnitTest` without requiring native `libsqlcipher.so`.
3. **Default vault folder (`id = "vault-root"`, `name = "Vault"`, `parentId = null`) (`assistant default`):** Automatically upserted via `VaultCatalogRepository.upsertFolder(...)` when unlocking or adding items so `VaultItemEntity`'s `FOREIGN KEY (folder_id) REFERENCES folders(id)` constraint is always satisfied under `PRAGMA foreign_keys = ON`.
4. **Encrypted blob directory & filename (`assistant default`):** Blobs are written atomically (`.tmp` + atomic move fallback) to `File(appContext.filesDir, "vault")/<itemId>.tpvb`, matching `defaultSearchScanPolicy(appContext)`'s excluded vault root path without creating a second unexcluded directory.
5. **In-app encrypted text notes (`mimeType = "text/plain"`) for B2 item creation (`assistant default`):** Exercises `VaultBlobCipher` AES-256-GCM encryption/decryption and Room `VaultItemEntity` persistence with zero manifest permissions (`ManifestSecurityPolicyTest` enforces 0 `<uses-permission>` entries) and without pulling Phase 3 SAF file import into B2.
6. **Secret & UI hygiene (`assistant default`):**
   - Passphrase input fields use `PasswordVisualTransformation` with autocorrect disabled, convert text to `CharArray` on submit, clear the Compose `String` immediately before launching IO work, and wipe every `CharArray` / plaintext `ByteArray` in `finally` blocks.
   - Zero logging (`android.util.Log` / `println`) of passphrases, keys, item titles, paths, or plaintext content.
   - `FLAG_SECURE` stays active on the Vault destination; locking or navigating away immediately clears decrypted preview state; `MainActivity.onDestroy()` closes `vaultViewModel` when `!isChangingConfigurations`.
7. **Search ViewModel independence in `MainActivity` (`assistant default`):** `MainActivity` continues constructing `searchViewModel` via `appGraph.createSearchViewModel(session = null)` so B2 does not modify Search behavior or introduce cross-feature coupling.

---

## 5. Verification Plan & `NOT VERIFIED` Boundaries

- **Verified by JVM unit tests (`:feature-vault:testDebugUnitTest`, `:app:testDebugUnitTest`, `:core-search:testDebugUnitTest`) and `./gradlew lintDebug`:**
  - Setup, unlock, lock, encrypted blob write/decrypt/tamper rejection, and clearing UI items/preview on lock.
  - Persisted lockout across simulated app restarts (wrong passphrases increment `failedAttempts` and trigger monotonic cooldown persisted to `lockout_state.properties`, surviving fresh `VaultKeyManager` + `VaultSessionController` + `VaultUiViewModel` instances).
  - Vault contents (`.tpvb` encrypted blobs, `vault_security` files, `the_perfect_vault.db*`, and vault item metadata) never appear in `LocalFileInventoryEnumerator` / `LocalFileSearchCoordinator` / `SearchUiViewModel` search results.
  - Existing `SearchModuleNoNetworkPolicyTest`, `ManifestSecurityPolicyTest`, `VaultStateNamingPolicyTest`, and `AppNavigationRoutesTest` continue to pass.
- **`NOT VERIFIED` on physical Android device:**
  - Android Keystore TEE/StrongBox hardware-backed key generation and invalidation behavior.
  - `BiometricPrompt` hardware authentication and biometric lockout flows.
  - SQLCipher native `libsqlcipher.so` on-disk database encryption and WAL behavior on a real device.
  - On-device `FLAG_SECURE` screenshot/recents blocking and real Compose UI rendering on Android.

## Current status addendum (2026-12-26; PR #111)

The Vault UI now includes an explicit **Delete entire Vault** action while unlocked. Confirmation is required. The action is wired through `AppGraph.wipeVault()` to `VaultWipeCoordinator`; it writes/fsyncs a durable intent, quiesces backup export, serializes against restore and session operations, deletes Vault data/sidecars/staging and key material, and retries an interrupted wipe at startup before restore recovery. Failures retain the intent and leave the Vault fail-closed. Exported backup files are not deleted. This is application-level deletion, not forensic flash sanitization; physical-device verification remains `NOT VERIFIED`.
