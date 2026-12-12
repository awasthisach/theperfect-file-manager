# पिछले 5 प्रॉम्प्ट और उनके उत्तर (Last 5 Prompts & Answers)

> **Evidence-First Honesty Note:**
> - **Prompts 3, 4, और 5** तथा उनके उत्तर 100% verbatim और सत्यापित हैं।
> - **Prompts 1 और 2** के कुछ अंतिम भाग पिछले context compaction के कारण truncate हो गए थे; जहाँ text compacted था उसे स्पष्ट रूप से `[compacted]` चिह्नित किया गया है और कोई भी शब्द मन से नहीं जोड़ा गया है।
> - चारों संलग्न design documents (`docs/B2_VAULT_UI.md`, `docs/VAULT_STREAMING_DESIGN.md`, `docs/B3_FILE_BROWSER.md`, `docs/B4_SETTINGS_PRIVACY.md`) disk पर मौजूद वास्तविक फ़ाइलों से ज्यों-के-त्यों (verbatim) शामिल किए गए हैं।

---

## क्रम 1 / 5 — Item B2 (Implementation: Vault UI & Encrypted Flow)

### Prompt 1

```text
Item B2 — on branch "main" only, at current origin/main (B1 के बाद का HEAD)। One item, one commit। कोई नई branch नहीं। Push नहीं। Commit मत कीजिए, सिर्फ diff दीजिए।

Goal: app/src/main/java/com/theperfectfilemanager में vault_placeholder_screen की जगह असली vault flow लगाना: passphrase setup और unlock (VaultKeyManager से), vault items की सूची (Room VaultItemEntity), encrypted blobs (VaultBlobCipher से)। Lockout persisted रहे।

Rules:
- Network calls न जोड़ें। Search modules को न बदलें, सिवाय यह सुनिश्चित करने के कि vault contents search results में न आएँ।
- Passphrase या key material कहीं log या plain storage में न जाए।
- कोई unrelated refactor नहीं। जहाँ engineering default चुनें, उसे "assistant default" लिखें।

Steps:
1. docs/B2_VAULT_UI.md लिखें (कोड से पहले): मौजूदा VaultKeyManager, VaultBlobCipher, VaultItemEntity और placeholder screen की स्थिति, और flow (setup, unlock, ... [remaining ~1,300 bytes compacted before this session segment]
```

### Answer 1

> *(Note: इस उत्तर का मूल chat text पिछले context compaction में संक्षिप्त हो गया था। नीचे सत्र के सत्यापित रिकॉर्ड और वास्तविक `docs/B2_VAULT_UI.md` का पूरा content दिया गया है।)*

- **किए गए प्रमुख बदलाव (कोई commit/push नहीं; सिर्फ़ diff `b2.patch`):**
  - `vault_placeholder_screen` को असली Vault flow से बदला गया:
    - बनाए गए नए फ़ाइल: `docs/B2_VAULT_UI.md`, `feature-vault/.../VaultUiViewModel.kt`, `feature-vault/.../VaultUiViewModelTest.kt`, `app/.../VaultScreen.kt`, `app/.../VaultSearchIsolationTest.kt`।
    - अपडेट किए गए फ़ाइल: `AppGraph.kt`, `AppShell.kt`, `MainActivity.kt`, `app/src/main/res/values/strings.xml`।
  - Passphrase setup और unlock (`VaultKeyManager` + `PassphrasePolicy`), persisted lockout (`PersistedVaultLockoutController` -> `lockout_state.properties`), Room-backed `VaultItemRecord` सूची (`VaultCatalogRepository`), AES-256-GCM encrypted blobs (`VaultBlobCipher` -> `filesDir/vault/<itemId>.tpvb`), Vault tab पर `FLAG_SECURE`, और Search परिणामों से Vault सामग्री का पूर्ण बहिष्करण (`VaultSearchIsolationTest`) लागू व सत्यापित किया गया।
- **सत्यापित परिणाम (Verified Test & Build Output):**
  - `:app`: 9 suites, 22 tests, 0 failures, 0 errors
  - `:feature-vault`: 4 suites, 9 tests, 0 failures, 0 errors
  - `:core-search`: 9 suites, 26 tests, 0 failures, 0 errors
  - `./gradlew lintDebug`: B2 फ़ाइलों में 0 warnings; `compile_applet`: PASS
  - Downloadable artifact: `b2.patch` (116,399 bytes)

#### `docs/B2_VAULT_UI.md` (पूरा content)

````markdown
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
````

---

## क्रम 2 / 5 — Item A3 (Design Note Only: Vault Blob Streaming Encryption & Decryption)

### Prompt 2

```text
Item A3 — design note only, on branch "main" only, at current origin/main। कोड न बदलें, कोई commit नहीं, कोई push नहीं।

Problem: core-security/src/main/java/com/theperfect/core/security/VaultBlobCipher.kt में (लगभग लाइन 146) encryptedFile.readBytes() पूरी फ़ाइल memory में पढ़ता है। बड़ी vault फ़ाइलों पर यह OutOfMemoryError दे सकता है।

Goal of this step: docs/VAULT_STREAMING_DESIGN.md लिखें जिसमें:
1. मौजूदा on-disk format (header, nonce, tag, chunk layout, अगर कोई है) असली कोड से पढ़कर लिखें, फ़ाइल और लाइन नंबर के साथ।
2. Streamed decrypt का प्रस्ताव: chunked AES-GCM या मौजूदा format के भीतर streaming, जो दोनों तरह से काम करे।
3. Backward compatibility: पुराने blobs (मौजूदा format) बिना data loss के पढ़े जाएँ। इसे साफ़ लिखें।
4. Test plan: पुराने format का round-trip, नए format का round-tr... [remaining ~787 bytes compacted; covered corrupted/tampered error tests, large 50 MB memory-bound test, irreversible data risk, and report format]
```

### Answer 2

- **स्थिति:** `docs/VAULT_STREAMING_DESIGN.md` लिख दिया गया है। कोई code change, commit, या push नहीं किया गया।
- **मौजूदा On-Disk Format की पुष्टि (असली कोड से):**
  - `VaultBlobCipher.kt` (lines 17–57, 68–175) और `PassphrasePolicy.kt` (`VaultCryptoConstants`, lines 247–254) के अनुसार मौजूदा format version `0x01` है:
    - Magic `"TPVB"` (4 bytes, `0..3`)
    - Version `0x01` (1 byte, `4`)
    - Random GCM IV / nonce (12 bytes, `5..16`)
    - `HEADER_BYTES = 17`, AAD = `header || '|' || blobId`
    - Single-shot AES-256-GCM ciphertext + 16-byte tag (कोई chunking नहीं; न्यूनतम 33 bytes)
  - OOM पथ: `line 146 readBytes()`, `line 119 copyOfRange`, `line 129 cipher.doFinal` के कारण ~3× heap memory उपयोग होता है।

#### `docs/VAULT_STREAMING_DESIGN.md` (पूरा content)

````markdown
# Vault Blob Streaming Encryption & Decryption Design (Item A3)

- **Status:** Design Note Only (no code changes made yet; awaiting owner approval on format upgrade / migration posture)
- **Scope:** `core-security` (`VaultBlobCipher.kt`) and its callers
- **Branch / Base:** `main` (current workspace HEAD after B1/B2; no new branch, no commit, no push)
- **Problem Statement:** `VaultBlobCipher.decryptFileVerified` currently reads the entire encrypted blob into heap via `encryptedFile.readBytes()` (`VaultBlobCipher.kt:146`), and `decryptBytes` allocates additional full-file copies (`copyOfRange` at line 119, `cipher.doFinal` at line 129). Large vault files can trigger `OutOfMemoryError` on Android.

---

## 1. Existing On-Disk Format (Verified From Code)

All details below are verified directly against the current source files.

### 1.1 Cryptographic Constants & Subkey Derivation

- **`core-security/src/main/java/com/theperfect/core/security/PassphrasePolicy.kt:247-254`** (`VaultCryptoConstants`):
  - `MASTER_DEK_BYTES = 32` (line 248)
  - `AES_KEY_BITS = 256` (line 249)
  - `GCM_IV_BYTES = 12` (line 250)
  - `GCM_TAG_BITS = 128` (line 251)
  - `GCM_TAG_BYTES = 16` (line 252)
  - `AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"` (line 253)
- **`core-security/src/main/java/com/theperfect/core/security/VaultBlobCipher.kt:17-57`** (`VaultSubkeyDeriver`):
  - `deriveFileBlobKey(masterDek)` (lines 26–27) derives a 32-byte `blobKey` from the 32-byte Master DEK using single-block RFC 5869 HKDF-SHA256 with:
    - `HKDF_SALT = "the-perfect-vault-hkdf-salt-v1"` (line 19)
    - `INFO_FILE_BLOB_KEY = "the-perfect:vault:file-blobs:v1"` (line 21)
  - Called by `VaultKeyManager.kt:174`.

### 1.2 Current On-Disk Binary Layout (Format Version `0x01`)

Defined in **`core-security/src/main/java/com/theperfect/core/security/VaultBlobCipher.kt:68-95, 97-133, 162-175`**:

| Byte Offset | Length | Field | Code Reference |
|---|---|---|---|
| `0..3` | 4 bytes | ASCII Magic `"TPVB"` (`0x54 0x50 0x56 0x42`) | `MAGIC` line 172; written line 78; checked lines 108–112 |
| `4` | 1 byte | Format version `0x01` (`FORMAT_VERSION: Byte = 1`) | line 173; written line 79; checked lines 113–115 |
| `5..16` | 12 bytes | Random GCM IV / nonce (`SecureRandom`) | line 76; written line 80; extracted line 118 |
| `17..(N - 17)` | `plaintext.size` bytes | Single-shot AES-256-GCM ciphertext | `cipher.doFinal(plaintext)` line 89; sliced line 119 |
| `(N - 16)..(N - 1)` | 16 bytes | Trailing 128-bit GCM authentication tag | produced by `AES/GCM/NoPadding` line 89; verified line 129 |

- **Header size:** `HEADER_BYTES = 4 + 1 + 12 = 17` bytes (line 174).
- **Minimum valid blob length:** `HEADER_BYTES + GCM_TAG_BYTES = 33` bytes (checked at lines 105–107).
- **Associated Data (AAD):** Built by `buildAad(header, blobId)` (lines 162–169) as:
  `header (17 bytes) || '|' (0x7C, 1 byte) || blobId.toByteArray(Charsets.UTF_8)`
  and passed to `cipher.updateAAD(...)` on encrypt (line 88) and decrypt (line 127). This prevents header tampering and blob-ID swap attacks.
- **Chunk layout:** **None.** Format `0x01` is strictly single-shot (one IV, one `Cipher.doFinal`, one trailing 16-byte GCM tag covering the entire file).

### 1.3 Observed Memory Amplification & OOM Path

- **`VaultBlobCipher.kt:140-160`** (`decryptFileVerified`):
  1. Line 146: `val encryptedBytes = encryptedFile.readBytes()` loads the entire encrypted file (~1× file size) into a contiguous JVM/ART `ByteArray`.
  2. Line 147 -> `decryptBytes` line 119: `val ciphertextWithTag = encryptedPayload.copyOfRange(HEADER_BYTES, encryptedPayload.size)` allocates a second full-file `ByteArray` (~2× live simultaneously).
  3. Line 129: `cipher.doFinal(ciphertextWithTag)` allocates the full plaintext `ByteArray` (~3× live simultaneously, plus JCA/Conscrypt internal GCM buffers).
  4. Line 150–158: Writes `plaintext` to `.${destinationFile.name}.stage.tmp` (line 152), moves atomically via `moveFileAtomicallyWithFallback(tmp, destinationFile)` (line 153; `AtomicFileMove.kt:25-51`), deletes `tmp` on error (line 155), and wipes `plaintext` in `finally` (line 158; note `encryptedBytes` and `ciphertextWithTag` are not explicitly wiped).
- **`VaultBlobCipher.kt:68-95`** (`encryptBytes`):
  - Exhibits the same ~3× in-memory amplification (`plaintext` + `ciphertextWithTag` + combined output array), and `VaultBlobCipher` currently has **no streaming `encryptFile(...)` method**.
- **Current production callers:**
  - `feature-vault/src/main/java/com/theperfect/feature/vault/VaultUiViewModel.kt:350` (`addEncryptedNote` calls `blobCipher.encryptBytes(...)`).
  - `feature-vault/src/main/java/com/theperfect/feature/vault/VaultUiViewModel.kt:416-423` (`openItemPreview` calls `blobFile.readBytes()` and `blobCipher.decryptBytes(...)`).
  - Existing unit tests: `core-security/src/test/java/com/theperfect/core/security/VaultBlobCipherAndSubkeyTest.kt:14-80` (2 tests).

---

## 2. Proposed Streaming Architecture

### 2.1 Why Streaming Within Format `0x01` Alone Is Not Sufficient

A tempting option is keeping format `0x01` unchanged and feeding 64 KiB slices from a `FileInputStream` into `Cipher.update(...)` -> staged temp file -> `Cipher.doFinal()` -> atomic move.

That helps **partially**, because it eliminates the app's own `readBytes()` + `copyOfRange()` copies (reducing ~3× heap down to ~1×), **but it does NOT solve OOM on Android**:

1. **Android Conscrypt / BoringSSL GCM decrypt buffering:** In `DECRYPT_MODE`, Android's JCA `AES/GCM/NoPadding` provider intentionally buffers **all** decrypted plaintext internally across `Cipher.update(...)` calls and withholds output until `Cipher.doFinal()` verifies the trailing 16-byte tag (preventing callers from processing unauthenticated plaintext). Peak memory inside Conscrypt remains **O(file_size)**.
2. **AEAD security invariant (`THREAT_MODEL.md`):** Releasing or writing unauthenticated plaintext before tag verification (e.g., via unauthenticated AES-CTR followed by a late tag check) violates authenticated-encryption guarantees and risks leaving unauthenticated bytes on disk if the process crashes.

**Conclusion:** Streaming `Cipher.update()` should still be used inside the **legacy `0x01` reader** to eliminate unnecessary 3× array copies for existing small/medium blobs, **but true O(1)-memory authenticated streaming for large files requires a chunked AEAD format (`0x02`).**

### 2.2 Recommended Design: Versioned Chunked AES-256-GCM (Format `0x02`) + Dual-Format Reader

Adopt a standard STREAM-style chunked AES-256-GCM format (`FORMAT_VERSION_V2 = 0x02`) while retaining full read support for `FORMAT_VERSION_V1 = 0x01`.

#### A. On-Disk Binary Layout (Format Version `0x02`)

**File Header (`HEADER_V2_BYTES = 25` bytes):**

| Byte Offset | Length | Field | Details |
|---|---|---|---|
| `0..3` | 4 bytes | ASCII Magic `"TPVB"` | Identical to v1 (`0x54 0x50 0x56 0x42`) |
| `4` | 1 byte | Format version `0x02` | `FORMAT_VERSION_V2 = 2` |
| `5..8` | 4 bytes | `chunkPlaintextSize` (big-endian uint32) | Assistant default: `65_536` (64 KiB). On read, strictly bounded to `4_096..1_048_576` (4 KiB..1 MiB) to block malformed-header memory DoS. |
| `9..24` | 16 bytes | `streamSalt` | Fresh per-blob 128-bit random salt from `SecureRandom` |

**Per-Blob Stream Subkey (RFC 5869 HKDF-SHA256):**

- `streamKey (32 bytes) = HKDF-SHA256(ikm = blobKey, salt = streamSalt, info = "the-perfect:vault:blob-v2:stream|" || blobId_utf8)`
- Rationale:
  - Eliminates multi-blob random-IV collision limits under a single `blobKey`.
  - Binds `blobId` into both the key derivation and per-chunk AAD.
  - Allows strictly monotonic deterministic nonces per chunk with zero nonce-reuse risk within the stream.
- `streamKey` is wiped via `Arrays.fill(streamKey, 0.toByte())` in a `finally` block.

**Per-Chunk Nonce (12 bytes / 96 bits):**

| Byte Offset | Length | Field |
|---|---|---|
| `0..7` | 8 bytes | `chunkIndex` (unsigned big-endian 64-bit integer: `0, 1, 2, ...`) |
| `8` | 1 byte | `finalFlag` (`0x00` = non-final chunk, `0x01` = final chunk) |
| `9..11` | 3 bytes | Reserved zero bytes (`0x00, 0x00, 0x00`) |

**Per-Chunk AAD:**

`headerV2 (25 bytes) || '|' (0x7C) || blobId (UTF-8) || '|' (0x7C) || chunkIndex (8-byte BE) || finalFlag (1 byte)`

This binds the entire header (`magic`, `version`, `chunkPlaintextSize`, `streamSalt`), the `blobId`, the chunk sequence index, and the final-chunk bit into every chunk's 128-bit GCM tag.

**Chunk Sequence Framing (offset `25..EOF`):**

- Plaintext of length `L >= 0` is partitioned into chunks of at most `chunkPlaintextSize` bytes:
  - Every non-final chunk (`finalFlag = 0x00`) encrypts **exactly** `chunkPlaintextSize` plaintext bytes -> wire size `chunkPlaintextSize + 16` bytes.
  - The final chunk (`finalFlag = 0x01`) encrypts `0..chunkPlaintextSize` plaintext bytes -> wire size `16..(chunkPlaintextSize + 16)` bytes.
  - An empty file (`L = 0`) produces exactly **1 chunk**: `chunkIndex = 0`, `finalFlag = 0x01`, 0 ciphertext bytes + 16-byte tag (total file size = `25 + 16 = 41` bytes).
- **Streaming lookahead (no known file size required):**
  - **Encrypt:** Read up to `chunkPlaintextSize` bytes into `plainBuf`, then peek 1 byte (or maintain a 1-byte carry). If EOF is reached, mark the current chunk `finalFlag = 0x01`; otherwise `finalFlag = 0x00` and carry the peeked byte into the next chunk. Works cleanly even when `L` is an exact multiple of `chunkPlaintextSize` (no redundant trailing 0-byte chunk).
  - **Decrypt:** Read up to `chunkPlaintextSize + 16` bytes into `cipherBuf`, then peek 1 byte from the stream:
    - If peek returns `-1` (EOF): this chunk MUST be the final chunk (`finalFlag = 0x01`). Its length must be `>= 16` (otherwise throw `VaultTamperException("Encrypted vault blob is truncated.")`).
    - If peek returns a byte (more data follows): this chunk MUST be a non-final chunk (`finalFlag = 0x00`) with exact length `chunkPlaintextSize + 16` (carry the peeked byte to the next chunk).
    - If 0 chunk bytes exist after the 25-byte header: throw `VaultTamperException("Encrypted vault blob is truncated.")`.

#### B. Security Guarantees Against All Chunk-Level Attacks

| Attack | Why It Fails Immediately |
|---|---|
| Bit flip in header (`chunkPlaintextSize`, `streamSalt`, etc.) | Header bytes are in AAD (and `streamSalt` feeds HKDF `streamKey`) -> `AEADBadTagException` -> `VaultTamperException` |
| Bit flip in any chunk ciphertext or tag | Chunk GCM tag fails -> `VaultTamperException` |
| Truncation (dropping trailing chunks) | Last remaining chunk is decrypted with `finalFlag = 0x01`, but was encrypted with `finalFlag = 0x00` -> nonce & AAD mismatch -> `VaultTamperException` |
| Appending trailing garbage / extra chunks | Real final chunk is decrypted with `finalFlag = 0x00`, but was encrypted with `finalFlag = 0x01` -> `VaultTamperException` |
| Reordering or swapping two chunks | `chunkIndex` mismatches nonce & AAD -> `VaultTamperException` |
| Duplicating or dropping an interior chunk | Subsequent `chunkIndex` values mismatch -> `VaultTamperException` |
| Swapping encrypted file between two `VaultItemEntity` rows (`blobId` mismatch) | HKDF `streamKey` and AAD both include `blobId` -> `VaultTamperException` |

#### C. Bounded Memory & Zero-Partial-Output Atomic Staging

- **Peak memory:** Fixed working buffers of ~`2 * chunkPlaintextSize` (~128 KiB with 64 KiB chunks) plus `BufferedInputStream`/`BufferedOutputStream` buffers (~16–64 KiB) — **strictly O(chunkPlaintextSize) (~256 KiB total)** regardless of whether the file is 1 KB, 50 MB, or 2 GB. Reusable arrays are wiped (`Arrays.fill(..., 0)`) in `finally`.
- **Atomic verified output (`decryptFileVerified`):**
  1. Open `encryptedFile` via `BufferedInputStream`, read first 5 bytes (`magic` + `version`).
  2. Create sibling temp file `.${destinationFile.name}.stage.tmp` in `destinationFile.parentFile`.
  3. Stream verified plaintext chunks into `tmp` via `BufferedOutputStream`.
  4. **Only after** the `finalFlag = 0x01` chunk passes GCM verification and EOF is reached: flush + close `tmp`, then call `moveFileAtomicallyWithFallback(tmp, destinationFile)` (`AtomicFileMove.kt:25-51`).
  5. On **any** `VaultTamperException`, `AEADBadTagException`, or `IOException` on chunk `k`: close streams and delete `tmp` in `catch`/`finally`. `destinationFile` is **never created or modified** — preserving the zero-partial-output guarantee.
- **Symmetric streaming encryption (`encryptFile`):**
  - Add `encryptFile(blobKey: ByteArray, blobId: String, sourceFile: File, destinationFile: File)` (plus optional `InputStream`/`OutputStream` helpers if needed by SAF import in Phase 3) that writes the v2 header + chunks to `.${destinationFile.name}.stage.tmp` and commits via `moveFileAtomicallyWithFallback(tmp, destinationFile)`.

#### D. Unified Dual-Format Dispatch

```text
Input bytes / File
       │
       ▼
Read bytes [0..4]: magic ("TPVB") + version
       │
       ├── magic != "TPVB" ──────────────► throw VaultTamperException
       │
       ├── version == 0x01 (legacy v1) ──► v1 single-shot AES-GCM reader
       │                                    (streamed Cipher.update -> .stage.tmp -> doFinal -> atomic move)
       │
       ├── version == 0x02 (chunked v2) ─► v2 chunked streaming AES-GCM reader
       │                                    (HKDF streamKey -> per-chunk GCM verify -> .stage.tmp -> atomic move)
       │
       └── other version ────────────────► throw VaultTamperException
```

- Both `decryptFileVerified(...)` and `decryptBytes(...)` use this same version dispatch, so existing callers (including `VaultUiViewModel.openItemPreview` at `VaultUiViewModel.kt:418`) transparently decrypt both `0x01` and `0x02` blobs.
- `encryptFile(...)` writes format `0x02`.
- `encryptBytes(...)` can also emit format `0x02` (recommended for a single active write format once approved) while keeping a `@VisibleForTesting` v1 encoder helper exclusively for backward-compatibility tests.

---

## 3. Backward Compatibility (Zero Data Loss)

1. **Transparent dual-format reads:** Existing `0x01` blobs remain 100% readable indefinitely. Byte offset `4` (`0x01` vs `0x02`) unambiguously identifies the blob format without heuristics or metadata changes.
2. **No Room / SQLCipher schema change:** `VaultItemEntity` stores `id`, `storageRelativePath`, `sizeBytes` (plaintext size), and `contentSha256` (plaintext SHA-256). None of these depend on whether the encrypted blob file is `0x01` or `0x02`.
3. **No key or envelope change:** `VaultKeyManager`, `PassphraseKeyWrapper`, `key_envelopes.properties`, and `VaultSubkeyDeriver.deriveFileBlobKey(masterDek)` remain unchanged.
4. **Migration posture options (requires owner decision — see Section 5):**
   - **Option 1 — Dual-read, no automatic migration (assistant default / safest):** Keep existing `0x01` blobs untouched on disk; write all new blobs as `0x02`. Zero risk of corrupting existing user files; existing small `0x01` blobs continue decrypting cleanly (and benefit from removing the 3× array copies in `decryptFileVerified`).
   - **Option 2 — Explicit or lazy atomic migration (`0x01` -> `0x02`):** Only if the owner wants existing `0x01` blobs converted to `0x02` (for example, if large `0x01` files already exist). Must follow strict crash-safe staging:
     1. Decrypt `0x01` blob while computing plaintext SHA-256.
     2. Re-encrypt to sibling `.migrate.v2.tmp` in format `0x02`.
     3. Verify decrypted SHA-256 matches `VaultItemEntity.contentSha256` (and verify the newly written `.migrate.v2.tmp` decrypts back cleanly).
     4. Atomically replace the original blob via `moveFileAtomicallyWithFallback`. Never delete or overwrite the original `0x01` file before verification succeeds.

---

## 4. Test Plan

All tests live in `core-security/src/test/java/com/theperfect/core/security/` (extending `VaultBlobCipherAndSubkeyTest.kt` or adding `VaultBlobCipherStreamingTest.kt`) and run locally on JVM via `./gradlew :core-security:testDebugUnitTest`.

1. **Legacy `0x01` Round-Trip & Golden Compatibility Tests:**
   - Decrypt a frozen v1 (`0x01`) fixture payload (exact byte layout produced by current `VaultBlobCipher.kt:68-95`: `"TPVB" + 0x01 + 12B IV + ciphertext + 16B tag`) via both `decryptBytes` and `decryptFileVerified` -> asserts exact plaintext match.
   - Verify tampered v1 ciphertext, tampered v1 header, truncated v1 (`< 33 bytes`), and swapped `blobId` on v1 all throw `VaultTamperException` and leave zero output file and zero `.stage.tmp` file.
2. **New `0x02` Streaming Round-Trip Tests:**
   - Edge sizes: `0` bytes (empty file), `1` byte, `15` bytes, `chunkSize - 1` (`65,535` B), exact `chunkSize` (`65,536` B), `chunkSize + 1` (`65,537` B), `2 * chunkSize` (`131,072` B), and `3 * chunkSize + 19` (`196,627` B).
   - Fresh randomness: encrypting identical input twice produces distinct `streamSalt` and distinct ciphertexts.
   - Cross-API compatibility: `encryptFile` -> `decryptBytes` (small payload) and `encryptBytes` -> `decryptFileVerified` both round-trip identically.
3. **Corrupted, Truncated, & Tampered File Negative Tests (Zero Partial Output):**
   - Invalid magic bytes (`"XXXX"`), unsupported version (`0x00`, `0x03`), out-of-bounds `chunkPlaintextSize` (`0`, `1024`, `2_000_000`, `0xFFFFFFFF`), flipped bit in `streamSalt`.
   - Truncated header (`< 25` bytes), header with 0 chunk bytes, truncation mid-chunk, and **whole-chunk truncation** (removing the final chunk so chunk `N - 2` sits at EOF).
   - **Trailing data injection:** appending 1 byte or a valid-looking extra chunk after the final chunk.
   - **Chunk tampering:** 1-bit flip in chunk 0, middle chunk, and final chunk tag.
   - **Chunk reordering & duplication:** swapping chunk 0 and chunk 1; duplicating chunk 0 into slot 1.
   - **Blob-ID swap attack:** decrypting valid v2 blob with `"blob-2"` instead of `"blob-1"`.
   - For **every** negative case: assert `VaultTamperException` is thrown, `destinationFile.exists() == false` (or unchanged when pre-existing), and no `.stage.tmp` file remains on disk.
4. **Large-File (50 MB) Streaming & Memory-Bound Test:**
   - Generate a deterministic 50 MB plaintext file directly to disk using a 64 KiB streaming buffer (never allocating 50 MB in RAM) while computing expected SHA-256.
   - Encrypt via `encryptFile` and decrypt via `decryptFileVerified` to a second file; assert output length == `50 * 1024 * 1024` bytes and streaming SHA-256 matches expected digest.
   - Verify bounded memory behavior:
     - Assert `VaultBlobCipher` chunk size stays bounded (`64 KiB`) and record JVM heap delta (`usedMemory = totalMemory - freeMemory` sampled before/during/after streaming) stays far below file size (e.g., `< 20 MB` delta for a 50 MB file; noting honestly that JVM heap sampling is an upper-bound sanity guard rather than a deterministic native-RSS benchmark, and full real-device Android memory profiling remains a Phase 8 device verification gate).
   - Mid-stream tamper on 50 MB file: flip 1 bit near the 25 MB offset, run `decryptFileVerified`, assert `VaultTamperException`, zero destination file, and zero leftover `.stage.tmp` file.

---

## 5. Irreversible Data Risk & Owner Decision

Introducing format `0x02` is a **backward-compatible (new app reads old blobs)** but **non-forward-compatible (old app cannot read new blobs)** on-disk format change. The owner must be aware of the following irreversible risks before implementation begins:

1. **Downgrade incompatibility (irreversible for newly written or migrated blobs):**
   - Current/older app builds strictly require `encryptedPayload[4] == 0x01` (`VaultBlobCipher.kt:113-115`). Any blob written in format `0x02` will fail with `VaultTamperException("Unsupported vault blob format version.")` if opened by an older build.
2. **Backup / restore compatibility coupling:**
   - Any vault backup snapshot containing `0x02` blobs can only be restored by an app version that supports `0x02`.
3. **In-place migration blast radius (if existing `0x01` blobs are migrated):**
   - Re-encrypting existing `0x01` blobs on disk touches existing user data. Even with atomic temp-file staging, SHA-256 verification, and `moveFileAtomicallyWithFallback`, bulk migration carries non-zero operational risk compared to leaving existing `0x01` blobs untouched on disk and supporting dual-format reads (`0x01` + `0x02`).
4. **Unchanged components (no risk to keys or DB):**
   - Master DEK, passphrase KDF/envelopes (`VaultKeyManager`), `VaultSubkeyDeriver`, and Room/SQLCipher schema are unaffected.

### Open Owner Decision (Before Coding A3)

- **Decision required:** Should existing `0x01` vault blobs remain untouched on disk (dual-read `0x01` + `0x02`, write new blobs as `0x02`), or should existing `0x01` blobs be migrated to `0x02`?
````

- **Owner के लिए एकमात्र सवाल:**
  > क्या पुराने vault blobs को नए format में migrate करना ठीक है?

---

## क्रम 3 / 5 — Item B3 (Design Note Only: File Browser SAF & MediaStore)

### Prompt 3

```text
Item B3 — design note only, on branch "main" only, at current origin/main। कोड न बदलें, कोई commit नहीं, कोई push नहीं।

Goal: docs/B3_FILE_BROWSER.md लिखें। Scope (OD-04): केवल Storage Access Framework (SAF) और MediaStore। कोई सीधी file-path access नहीं, कोई MANAGE_EXTERNAL_STORAGE permission नहीं।

Steps:
1. मौजूदा manifest और permissions की स्थिति पढ़कर लिखें (AndroidManifest.kt या xml), और मौजूदा feature modules (जैसे feature-browser) में क्या है।
2. SAF (ACTION_OPEN_DOCUMENT_TREE) और MediaStore के लिए प्रस्तावित navigation: folder tree, file list, metadata, और sorting।
3. Staged import और export का flow: import पहले staging area में, फिर verify, फिर वास्तविक vault या storage में। Export के लिए SAF का CreateDocument।
4. Vault फ़ाइलें browser में दिखें या नहीं: default यह होगा कि vault सामग्री browser में न दिखे, जब तक vault unlocked न हो। इसे assistant default के रूप में चिह्नित करें।
5. Test plan: SAF URI validation, MediaStore query का fake, और staged import का rollback।
6. NOT VERIFIED सूची: असली device पर SAF picker, SD card, Android versions का फ़र्क।

Report:
- docs/B3_FILE_BROWSER.md का पूरा content
- Manifest और permissions की मौजूदा स्थिति (फ़ाइल और लाइन)
- कोई सवाल हो तो एक ही, सिर्फ़ तभी जब कोई फ़ैसला owner का हो
```

### Answer 3

- **स्थिति:** `docs/B3_FILE_BROWSER.md` लिख दिया गया है। कोई code change, commit, या push नहीं किया गया।
- **Manifest और Permissions की मौजूदा स्थिति (फ़ाइल और लाइन):**
  - `app/src/main/AndroidManifest.xml:1-28` — **0 `<uses-permission>`**, `android:allowBackup="false"` (line 6), `dataExtractionRules` (line 7), `fullBackupContent` (line 8)।
  - `core-ocr/src/main/AndroidManifest.xml:10-15` — `tools:node="remove"` के साथ transitive `INTERNET` और `ACCESS_NETWORK_STATE` हटाए गए हैं।
  - `app/src/test/java/com/theperfectfilemanager/ManifestSecurityPolicyTest.kt:38-43` — 0 `<uses-permission>` enforce करता है।
  - `docs/PERMISSIONS.md:3, 9, 21, 24` और `docs/OWNER_DECISIONS.md:15, 23` (`OD-04`, `OD-16`) — केवल SAF/MediaStore; `MANAGE_EXTERNAL_STORAGE` निषिद्ध।
  - `feature-browser/src/main/` पूरी तरह खाली है और `core-storage/src/main/` में केवल Phase S1 indexer फ़ाइलें हैं।

#### `docs/B3_FILE_BROWSER.md` (पूरा content)

````markdown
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
````

- **Owner के लिए एकमात्र सवाल:**
  > क्या B3 को **0 permissions** पर रखें (SAF + Android Photo Picker + app-owned MediaStore), या अन्य apps की MediaStore media browse करने के लिए `READ_MEDIA_*` (और API 26–32 के लिए `READ_EXTERNAL_STORAGE`) जोड़ने की अनुमति दें?

---

## क्रम 4 / 5 — Item B4 (Design Note Only: Settings & Privacy)

### Prompt 4

```text
Item B4 — design note only, on branch "main" only, at current origin/main। कोड न बदलें, कोई commit नहीं, कोई push नहीं।

Goal: docs/B4_SETTINGS_PRIVACY.md लिखें।

Constraints:
- Privacy policy का टेक्स्ट, email और URL owner के हैं (OD-22)। इन्हें आप न लिखें, न गढ़ें। Policy text एक placeholder रहेगा, जिसे owner बाद में भरेगा।
- docs/DATA_MAP.md और docs/RETENTION_AND_DELETION_PROPOSAL.md को स्रोत मानें, और जो वहाँ लिखा है उसी के आधार पर settings लिखें।

Steps:
1. docs/DATA_MAP.md का सारांश दें: कौन सा डेटा कहाँ रहता है (index, OCR text, embeddings, vault, backup)। फ़ाइल और सेक्शन के साथ।
2. Settings screen के options का प्रस्ताव: index delete (एक-क्लिक), folder exclusion, indexing pause/resume, और vault lock timeout। हर option का वह असली कोड दें जो उसे सपोर्ट करता है। अगर कोड नहीं है, तो "NOT IMPLEMENTED" लिखें।
3. Privacy screen: placeholder text, और जो दावे हों वे केवल वही हों जो tested हैं (OD-12 के हिसाब से)।
4. Test plan: index delete पूरी तरह हटाता है (embeddings सहित), और folder exclusion लागू होता है।
5. Owner के लिए सिर्फ़ तीन चीज़ें माँगें: privacy policy text, support email, और privacy URL। एक ही सूची में।

Report:
- docs/B4_SETTINGS_PRIVACY.md का पूरा content
- कौन से settings असली कोड से जुड़े हैं और कौन से नहीं (फ़ाइल नाम के साथ)
- Owner से चाहिए तीन चीज़ें (सूची)
```

### Answer 4

- **स्थिति:** `docs/B4_SETTINGS_PRIVACY.md` (प्रारंभिक design-note संस्करण) बिना किसी code change, commit, या push के लिखा गया। *(नोट: इसके बाद क्रम 5 में B4 implementation करते समय `docs/B4_SETTINGS_PRIVACY.md` को अद्यतन किया गया था — उसका पूरा अंतिम पाठ नीचे क्रम 5 में है।)*
- **कौन से settings असली कोड से जुड़े थे और कौन से नहीं (B4 implementation से पहले की स्थिति):**
  - **असली कोड में मौजूद (core + `SearchUiViewModel`, `feature-settings` में wiring बाकी):**
    - **Index Delete (एक-क्लिक):** `ResumableIndexController.kt:114-120` (`deleteEntireIndex()`), Room stores (`RoomFileInventoryStore`, `RoomOcrTextStore`, `RoomEmbeddingIndexStore`, `RoomIndexControlStore`), और `SearchUiViewModel.kt:229-250`।
    - **Folder Exclusion:** `ResumableIndexController.kt:74-105` (`addExcludedFolder`, `removeExcludedFolder`, `getExcludedFolders`), `RoomIndexControlStore.kt`, और `SearchUiViewModel.kt:206-227`।
    - **Indexing Pause / Resume:** `ResumableIndexController.kt:64-72, 126-131` (`requestPause`, `clearPauseRequest`, `runOrResume`), `AndroidDeviceHealthProvider.kt`, और `SearchUiViewModel.kt:157-204`।
  - **`NOT IMPLEMENTED` (उस समय तक):**
    - **User-configurable Vault Lock Timeout:** `VaultSessionController.kt:39, 179-186, 280-287, 307` और `AppGraph.kt:89-96` में केवल fixed 5-minute timeout था।
    - **`feature-settings` UI और `AppShell` route:** `feature-settings/src/main/` खाली था।
    - **`core-backup` (Phase 4), `core-drive` (Phase 6), और `OD-10` trash auto-purge:** `NOT IMPLEMENTED`।
- **Owner से चाहिए तीन चीज़ें (`OD-22`):**
  1. **Privacy Policy text** (अंतिम wording जो `docs/DATA_MAP.md` से मेल खाए)
  2. **Support email**
  3. **Privacy Policy URL**

---

## क्रम 5 / 5 — Item B4 (Implementation: Settings & Privacy Screens + `b4.patch`)

### Prompt 5

```text
Item B4 — on branch "main" only, at the post-B2 main commit (CI green). If your base is not this commit, stop and report the base SHA. One item, one commit. No new branch. Do not push. Do not commit; output a diff file only.

Goal: Settings और Privacy screen, backed by real code.

Rules:
- No network calls, no new Android permissions, no ML binary.
- Privacy policy text, support email and URL are owner inputs (OD-22). Keep them as clearly marked placeholders. Do not invent them.
- Engineering defaults: mark each one "assistant default" in the design note.
- No unrelated refactor. Do not change search or vault logic except where listed.

Steps:
1. Write docs/B4_SETTINGS_PRIVACY.md first, from the actual code. List what exists and what is NOT IMPLEMENTED (settings screen, configurable auto-lock, backup, Drive).
2. Settings screen in feature-settings (module already exists, currently empty) with:
   a. Auto-lock timeout presets: 1, 5, 15, 30 minutes. Persist in an app-private preferences store. VaultSessionController must read the new idleTimeoutMs; if the current idle time already exceeds a lower new value, lock immediately.
   b. "Delete entire index" button wired to ResumableIndexController.deleteEntireIndex() with a confirm step.
   c. Folder exclusions: list, add, remove, wired to addExcludedFolder and the existing remove path.
3. Privacy screen: placeholder policy text, plus only the claims that have tests (docs/DATA_MAP.md is the source). Add the route to AppShell, keep the SEARCH and VAULT routes and test tags unchanged.
4. Tests:
   a. Timeout preference survives a store re-create (round-trip).
   b. Lowering the timeout below current idle locks the vault at once.
   c. deleteEntireIndex removes indexed files, OCR and embeddings (fake stores).
   d. The no-network static test still passes for feature-settings.
5. Verify: ./gradlew :feature-settings:testDebugUnitTest :feature-vault:testDebugUnitTest :app:testDebugUnitTest and ./gradlew lintDebug. Report exact suites, tests, failures, errors.
6. Save the diff as a plain text file b4.patch (against the base SHA), with every blank context line keeping its single leading space, and no lines cut.

Report:
- The full docs/B4_SETTINGS_PRIVACY.md (code block)
- Test counts and lint output
- b4.patch as a downloadable file (or the full diff in one code block)
- Engineering defaults chosen, marked "assistant default"
- Owner inputs still missing (OD-22 list)
- NOT VERIFIED on device: settings persistence after app kill, real auto-lock timing
```

### Answer 5

- **Base Note:** AI Studio sandbox में `.git` directory नहीं है (इसलिए कोई local HEAD SHA उपलब्ध नहीं); `b4.patch` को post-B2 फ़ाइलों के साफ़ pre-B4 snapshot के विरुद्ध तैयार किया गया और `git apply` से byte-for-byte सत्यापित किया गया। कोई commit या push नहीं किया गया।
- **सत्यापित Test Counts (`./gradlew :feature-settings:testDebugUnitTest :feature-vault:testDebugUnitTest :core-search:testDebugUnitTest :app:testDebugUnitTest --rerun-tasks` -> `BUILD SUCCESSFUL`):**
  - `:feature-settings`: **4 suites, 8 tests, 0 failures, 0 errors, 0 skipped** (`FeatureSettingsSkeletonTest` 1, `SettingsPolicyTest` 2, `SettingsUiViewModelTest` 3, `VaultLockTimeoutStoreTest` 2)
  - `:feature-vault`: **4 suites, 10 tests, 0 failures, 0 errors, 0 skipped** (`FeatureVaultSkeletonTest` 1, `VaultSessionControllerTest` 5, `VaultStateNamingPolicyTest` 1, `VaultUiViewModelTest` 3)
  - `:core-search`: **9 suites, 26 tests, 0 failures, 0 errors, 0 skipped** (`SearchModuleNoNetworkPolicyTest` अब `feature-settings` को भी कवर करता है)
  - `:app`: **9 suites, 22 tests, 0 failures, 0 errors, 0 skipped** (`AppNavigationRoutesTest` 2, `ManifestSecurityPolicyTest` 5, `VersionCatalogPolicyTest` 5, `VaultSearchIsolationTest` 2, आदि)
- **Lint & Build Output:**
  - `./gradlew lintDebug`: सभी 14 modules में `BUILD SUCCESSFUL`; किसी भी B4 फ़ाइल पर 0 errors/warnings।
  - `compile_applet`: `Build succeeded`।
- **Diff Artifact (`b4.patch`):**
  - Downloadable artifact `b4.patch` (`97,316` bytes, `2,173` lines, `18` files: 9 modified + 9 new; हर खाली context line में एक leading space; `git apply` से byte-for-byte verified)।
- **Engineering Defaults (`assistant default`):**
  1. App-private `java.util.Properties` store (`filesDir/settings/vault_settings.properties`) atomic temp-file move के साथ।
  2. Default timeout `5 minutes`, presets `1, 5, 15, 30` minutes (missing/corrupt fallback = 5 min)।
  3. Decoupled `VaultLockTimeoutApplier` functional interface (`AppGraph` में `VaultSessionController.updateIdleTimeout` से wired)।
  4. `AppDestination.SETTINGS` tab + `AppShellRoutes.PRIVACY` sub-route (`SEARCH`, `VAULT`, और उनके test tags अपरिवर्तित)।
  5. Index delete के लिए Material 3 confirmation `AlertDialog`।
  6. `OD-22` के लिए स्पष्ट `PLACEHOLDER` / `TBD` constants (`PrivacyPolicyPlaceholders`)।
- **Owner Inputs Still Missing (`OD-22`):**
  1. Privacy Policy text
  2. Support email address
  3. Public Privacy Policy URL
- **`NOT VERIFIED` on Device:**
  - Real app kill / reboot के बाद settings persistence
  - Android doze/sleep के दौरान वास्तविक auto-lock timing
  - Real Android OS `allowBackup="false"` व्यवहार और on-device `libsqlcipher.so`

#### `docs/B4_SETTINGS_PRIVACY.md` (पूरा content)

````markdown
# Settings & Privacy Screen Design & Implementation Note (Item B4)

- **Status:** Item B4 Implementation (post-B2 `main`, zero new permissions, zero network calls, zero ML binaries)
- **Target Modules:** `feature-settings`, `feature-vault` (`VaultSessionController.updateIdleTimeout`), `app` (`AppGraph`, `AppShell`, `MainActivity`, `strings.xml`), `core-search` (`SearchModuleNoNetworkPolicyTest`)
- **Source Documents:** `docs/DATA_MAP.md`, `docs/RETENTION_AND_DELETION_PROPOSAL.md`, `docs/OWNER_DECISIONS.md` (`OD-10`, `OD-12`, `OD-22`)
- **Hard Constraints:**
  - Privacy policy text, support email, and privacy URL belong strictly to the owner (`OD-22`). They remain clearly marked placeholders and are never fabricated.
  - All claims displayed in the Privacy Screen are backed strictly by existing tests and `docs/DATA_MAP.md` (`OD-12`).
  - No dead-end controls for unimplemented modules (`core-backup`, `core-drive`).

---

## 1. Existing Code vs `NOT IMPLEMENTED` Audit (Verified From Source)

### 1.1 What Already Exists in Code
- **One-click index deletion:** `core-search/src/main/java/com/theperfect/core/search/ResumableIndexController.kt:114-120` (`deleteEntireIndex()` clears `fileInventoryStore`, `ocrTextStore`, `embeddingIndexStore`, and `indexControlStore.clearCheckpoint()`), backed by `RoomFileInventoryStore`, `RoomOcrTextStore`, `RoomEmbeddingIndexStore`, and `RoomIndexControlStore` (`core-data`), and already wired in `SearchUiViewModel.kt:229-250`.
- **Folder exclusions:** `ResumableIndexController.kt:74-105` (`addExcludedFolder` on `Dispatchers.IO` persisting exclusion + retroactively purging matching inventory, OCR, and embeddings; `removeExcludedFolder`; `getExcludedFolders`), backed by `RoomIndexControlStore` / `IndexControlDao`, and already wired in `SearchUiViewModel.kt:206-227`.
- **Indexing pause / resume:** `ResumableIndexController.kt:64-72, 126-131` (`requestPause`, `clearPauseRequest`, `runOrResume`), `AndroidDeviceHealthProvider.kt`, and `SearchUiViewModel.kt:157-204`.
- **Fixed 5-minute vault idle auto-lock:** `feature-vault/src/main/java/com/theperfect/feature/vault/VaultSessionController.kt:39, 179-186, 280-287, 307` (`DEFAULT_IDLE_TIMEOUT_MS = 5 * 60 * 1000L`, monotonic `SystemClock.elapsedRealtime()`).
- **Encrypted Room v6 database (`the_perfect_vault.db`) & AES-256-GCM vault blobs:** `core-data/src/main/java/com/theperfect/core/data/db/ThePerfectDatabase.kt:22-55`, `core-security/src/main/java/com/theperfect/core/security/VaultBlobCipher.kt`, `app/src/main/java/com/theperfectfilemanager/AppGraph.kt:68-96`.

### 1.2 What Was `NOT IMPLEMENTED` Before B4 (and What Remains `NOT IMPLEMENTED`)
- **Settings screen & Privacy screen (`feature-settings/src/main/`):** Empty before B4 — **implemented in B4** (`SettingsScreen`, `PrivacyScreen`, `SettingsUiViewModel`, `VaultLockTimeoutStore`).
- **Configurable vault auto-lock timeout:** `NOT IMPLEMENTED` before B4 (hardcoded 5-minute `val` in `VaultSessionController`) — **implemented in B4** via `FileVaultLockTimeoutStore` + `VaultSessionController.updateIdleTimeout(...)`.
- **Local encrypted backup & restore (`core-backup/src/main/`):** **`NOT IMPLEMENTED`** (Phase 4). Omitted from Settings UI (no dead-end buttons).
- **Google Drive sync (`core-drive/src/main/`):** **`NOT IMPLEMENTED`** (Phase 6; `OD-09` pending; `OD-14` disables scheduled cloud backup). Omitted from Settings UI.
- **Trash auto-purge policy (`OD-10`):** **`NOT IMPLEMENTED`** (deferred per `docs/RETENTION_AND_DELETION_PROPOSAL.md:3-4, 25`). Omitted from Settings UI.

---

## 2. Data Storage Summary (From `docs/DATA_MAP.md` & `docs/RETENTION_AND_DELETION_PROPOSAL.md`)

> **Parity Notice (`docs/DATA_MAP.md:3`):** `docs/DATA_MAP.md` currently records the Phase 1 database tables (`v2`) plus planned Phases 2–7, while the Room database is now at `v6` (`ThePerfectDatabase.kt:54`). `docs/DATA_MAP.md` must be updated to itemize Room `v6` index/OCR/embedding tables before any Release Candidate.

| Data Category | Source Doc Reference | Local Storage Location | Protection | Leaves Device? |
|---|---|---|---|---|
| **Local File Index** (`indexed_files`, `index_checkpoints`, `excluded_folders`) | `docs/DATA_MAP.md` (`Phase 1 -> §3`, line 20) | `the_perfect_vault.db` (`ThePerfectDatabase.kt:28, 31-32`) | Room + SQLCipher configured (`libsqlcipher.so` runtime encryption: `NOT VERIFIED`) | Never (`0` network permissions) |
| **On-Device OCR Text** (`ocr_text_entries`) | `docs/DATA_MAP.md` (`Planned Data Flows`, line 35); `docs/RETENTION_AND_DELETION_PROPOSAL.md` (`§1.2–1.3`, lines 12–16) | `the_perfect_vault.db` (`ThePerfectDatabase.kt:29`) | Stored locally inside encrypted DB; transitive `INTERNET` stripped in `core-ocr/src/main/AndroidManifest.xml:10-15` | Never |
| **Local Embeddings** (`embedding_vectors`) | Added in Phase S3 (to be itemized in `DATA_MAP.md` before RC) | `the_perfect_vault.db` (`ThePerfectDatabase.kt:30`) | Stored locally inside encrypted DB (`S-3` model binary unshipped / `STOP`) | Never |
| **Vault Data** (Keys, Lockout, Catalog, Blobs) | `docs/DATA_MAP.md` (`Phase 1 -> §3`, lines 20–21; `Planned Data Flows`, lines 32–33); `docs/RETENTION_AND_DELETION_PROPOSAL.md` (`§1.1–1.2, §1.5`) | `noBackupFilesDir/vault_security/` (`key_envelopes.properties`, `lockout_state.properties`), `the_perfect_vault.db`, `filesDir/vault/*.vblob` | Auth-bound Keystore KEK / PBKDF2-HMAC-SHA256 + AES-256-GCM AEAD; `allowBackup="false"` | Never automatically; only via explicit user export or future manual backup |
| **Settings Preferences** (Vault Auto-Lock Timeout) | Added in Item B4 (`assistant default`) | `filesDir/settings/vault_settings.properties` | App-private file; atomic temp-file move; excluded from Android Auto Backup (`allowBackup="false"`) | Never |
| **Backups** (Local Archive & Google Drive) | `docs/DATA_MAP.md` (lines 21, 34, 36); `docs/RETENTION_AND_DELETION_PROPOSAL.md` (`§1.4`, line 18) | Android Auto Backup disabled; `core-backup` and `core-drive` are **`NOT IMPLEMENTED`** | N/A until Phases 4 & 6 | Never in current build |

---

## 3. Engineering Defaults Chosen (`assistant default`)

Every engineering default below is an **`assistant default`** (can be revised by the owner later):

1. **Preferences persistence (`assistant default`):** App-private `java.util.Properties` file at `filesDir/settings/vault_settings.properties` via `FileVaultLockTimeoutStore` using atomic temp-file + `Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)` with fallback (reusing the same zero-dependency, JVM-testable pattern as `FileLockoutStateStore` without adding DataStore to `gradle/libs.versions.toml`).
2. **Default auto-lock timeout (`assistant default`):** `5 minutes` (`VaultLockTimeoutPreset.FIVE_MINUTES`, matching existing `VaultSessionController.DEFAULT_IDLE_TIMEOUT_MS`); selectable presets are `1, 5, 15, 30` minutes; corrupt/missing preference values fall back safely to `5 minutes`.
3. **Decoupled feature-module wiring (`assistant default`):** `feature-settings` communicates timeout changes through a functional interface `VaultLockTimeoutApplier` wired to `VaultSessionController.updateIdleTimeout(...)` inside `AppGraph`, avoiding a direct `feature-settings -> feature-vault` Gradle dependency.
4. **Navigation shell routes (`assistant default`):** Add `AppDestination.SETTINGS` (`route = "settings"`, testTag `"nav_tab_settings"`) as a third bottom-navigation tab and `AppShellRoutes.PRIVACY` (`route = "privacy"`) as a sub-route navigated from Settings with back navigation, leaving `AppShellRoutes.SEARCH`, `AppShellRoutes.VAULT`, `START_DESTINATION`, `"nav_tab_search"`, and `"nav_tab_vault"` completely unchanged.
5. **Destructive delete confirmation (`assistant default`):** Clicking "Delete entire index" opens a Material 3 confirmation `AlertDialog` before calling `ResumableIndexController.deleteEntireIndex()`. When `isIndexStoreWired == false` (encrypted index stores not yet unlocked/wired), destructive index controls show an honest disabled notice.
6. **OD-22 placeholder format (`assistant default`):** Privacy policy text, support email, and privacy URL are stored as explicit placeholder constants (`PrivacyPolicyPlaceholders`) and string resources clearly labeled `PLACEHOLDER` / `TBD` until supplied by the owner.

---

## 4. Settings & Privacy Screen Specification

### 4.1 Settings Screen (`feature-settings/.../SettingsScreen.kt`)
- **Vault Auto-Lock Timeout Card:** Four selectable Material 3 `FilterChip` presets (`1 min`, `5 min`, `15 min`, `30 min`). Selecting a preset persists the new timeout via `VaultLockTimeoutStore` and immediately applies it to `VaultSessionController.updateIdleTimeout(...)`. If the vault is currently unlocked and its idle duration already meets or exceeds the lower timeout, `VaultSessionController` locks immediately, closes the DB session, wipes key material, and Settings displays confirmation that the vault was locked immediately.
- **Local Search Index Card:**
  - **"Delete entire index"** button with mandatory confirmation dialog wired to `ResumableIndexController.deleteEntireIndex()`.
  - **Folder Exclusions** list with path input, Add button (wired to `ResumableIndexController.addExcludedFolder`), and per-folder Remove button (wired to `ResumableIndexController.removeExcludedFolder`).
- **Privacy & Data Card:** Navigates to `PrivacyScreen` (`AppShellRoutes.PRIVACY`).

### 4.2 Privacy Screen (`feature-settings/.../PrivacyScreen.kt`)
- **Privacy Policy Section (`OD-22` placeholders):** Renders explicit owner-required placeholders for Privacy Policy text, support email, and Privacy Policy URL — never fabricated values.
- **Verified Local Build Facts (Source: `docs/DATA_MAP.md`, strict `OD-12` discipline):**
  - Zero network permissions declared (`ManifestSecurityPolicyTest`, `SearchModuleNoNetworkPolicyTest`).
  - Zero analytics, crash-reporting, or ad SDKs (`VersionCatalogPolicyTest`).
  - Android Auto Backup and device transfer disabled in manifest (`ManifestSecurityPolicyTest`; OS runtime behavior `NOT VERIFIED`).
  - Local-only storage for vault items, index metadata, OCR text, and embeddings; vault contents excluded from search (`VaultSearchIsolationTest`, `VaultBlobCipherAndSubkeyTest`).
  - Deletion removes local database records and unlinks files (no "military-grade secure delete" or "zeroization" claims per `RETENTION_AND_DELETION_PROPOSAL.md:14`).

---

## 5. Verification & Test Plan

1. **Timeout preference round-trip (`VaultLockTimeoutStoreTest`):** Writing each preset (`1, 5, 15, 30` min) and re-creating `FileVaultLockTimeoutStore` on the same file restores the exact persisted timeout; missing or corrupted files fall back to 5 minutes.
2. **Immediate lock on lowered timeout (`VaultSessionControllerTest`):** Unlock vault with 30-min timeout, advance monotonic clock by 6 minutes, lower timeout to 5 minutes -> `updateIdleTimeout` returns `true`, state becomes `VaultState.Locked`, DB session closes, and `DatabaseKeyMaterial` is wiped immediately.
3. **Complete index deletion & folder exclusions (`SettingsUiViewModelTest`):**
   - `deleteEntireIndex()` clears fake `FileInventoryStore`, `OcrTextStore`, `EmbeddingIndexStore` (both TEXT & IMAGE embeddings), and `IndexControlStore` checkpoint while preserving `excludedFolders`.
   - `addExcludedFolder` / `removeExcludedFolder` persist exclusions, purge matching indexed files/OCR/embeddings, and refresh UI state.
4. **Static no-network & OD-12/OD-22 policy tests (`SearchModuleNoNetworkPolicyTest` + `SettingsPolicyTest`):**
   - `SearchModuleNoNetworkPolicyTest` includes `feature-settings` and passes with zero network API imports/references.
   - `SettingsPolicyTest` verifies zero network APIs, zero forbidden `OD-12` claims, and explicit `OD-22` placeholders in `feature-settings/src/main`.
5. **App route regression (`AppNavigationRoutesTest`):** Verifies `SEARCH`, `VAULT`, `SETTINGS`, `PRIVACY` routes and unchanged `START_DESTINATION = "search"`.

### `NOT VERIFIED` on Physical Device
- Settings persistence across real Android process kill / reboot.
- Real-device auto-lock timing under Android doze/sleep and foreground/background transitions.
- Real Android OS `allowBackup="false"` behavior and on-device `libsqlcipher.so` encryption.

---

## 6. Owner Inputs Still Missing (`OD-22`)

1. **Privacy Policy text** (final wording matching `docs/DATA_MAP.md`)
2. **Support email address**
3. **Public Privacy Policy URL**
````
