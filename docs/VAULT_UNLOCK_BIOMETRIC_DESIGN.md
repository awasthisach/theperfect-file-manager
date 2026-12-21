# Vault Biometric & Device Credential Unlock Design (Item U1)

- **Status:** **IMPLEMENTED** in `:core-model`, `:core-security`, `:feature-vault`, and `:app` (`androidx.biometric:biometric:1.4.0`, `AndroidBiometricAuthGateway.kt`, `VaultBiometricUnlockTest`). Physical-hardware TEE/StrongBox and `BiometricPrompt` runtime behavior remain **`NOT VERIFIED on device`**.
- **Note:** Sections below preserve the original design baseline for traceability. Where the design text refers to *"not yet wired"* or `biometric:1.1.0`, the implemented repository now uses `androidx.biometric:biometric:1.4.0`, wires `AndroidBiometricAuthGateway` into `MainActivity` / `VaultScreen` / `VaultUiViewModel`, and includes unit test coverage (`VaultBiometricUnlockTest`).
- **SDK Range (`OD-16`, `app/build.gradle.kts:14-15`):** `minSdk = 26` (Android 8.0) .. `targetSdk = 36`
- **Security Policy Baseline:** `OD-05`, `docs/VAULT_RECOVERY_POLICY.md` (compromised app process in scope; 4–6 digit standalone app-PIN prohibited; zero network calls; auto-wipe disabled).

---

## 1. Original Design Baseline (Historical Traceability)

> **Historical note:** At the time this design note was originally drafted, biometric unlock was not wired into the UI. It is now wired and unit-tested via fakes; physical-device hardware behavior remains **`NOT VERIFIED on device`**.

### 1.1 `VaultKeyManager` & `FileVaultKeyEnvelopeStore`
- **File:** `core-security/src/main/java/com/theperfect/core/security/VaultKeyManager.kt`
- **`VaultKeyEnvelopes` (`lines 14-20`):** Already models dual wrapped copies of the same 32-byte Master DEK: `keystoreWrappedDek: KeystoreWrappedDek?` and `passphraseWrappedDek: PassphraseWrappedDek?`.
- **`FileVaultKeyEnvelopeStore` (`lines 33-122`):**
  - Persists wrapped envelopes atomically (`.key_envelopes.properties.tmp` + `moveFileAtomicallyWithFallback`, `lines 94-101`) to `appContext.noBackupFilesDir/vault_security/key_envelopes.properties` (wired at `AppGraph.kt:91-93, 130`).
  - `schema_version = 1` (`line 80`) already stores both `ks.alias`, `ks.iv`, `ks.ct` (`lines 113-115`) and `pw.salt`, `pw.iv`, `pw.ct`, `pw.iterations`, `pw.kdf` (`lines 116-120`). Zero envelope schema migration is required to add a Keystore wrap to an existing passphrase-only vault.
- **`VaultKeyManager` (`lines 193-415`):**
  - Enforces `require(keystoreKekProvider.requiresUserAuthentication)` in `init` (`lines 200-204`).
  - **Currently wired from UI:** `initializeWithPassphraseOnly` (`lines 251-267`) and `unlockWithPassphrase` (`lines 324-367`).
  - **Already implemented but NOT wired from UI:**
    - `prepareKeystoreEnrollmentCipher()` (`lines 217-220`)
    - `initializeWithAuthenticatedKeystoreCipher(authenticatedEncryptCipher, optionalPassphrase)` (`lines 226-246`)
    - `prepareKeystoreUnlockCipher()` (`lines 273-279`)
    - `unlockWithAuthenticatedKeystoreCipher(authenticatedDecryptCipher, nowElapsedMs)` (`lines 281-322`)
    - `rewrapKeystoreWithActiveHandle(activeHandle, authenticatedEncryptCipher)` (`lines 373-386`)
    - `setOrRotatePassphraseWithActiveHandle(activeHandle, newPassphrase)` (`lines 391-405`)
    - `reportHardwareBiometricLockout(permanent)` (`lines 407-408`)
  - `VaultKeyHandle` (`lines 129-182`) derives separate 32-byte `databaseKey` and `fileBlobKey` subkeys from `masterDek` (`lines 173-174`) and wipes all three byte arrays in `wipe()` / `close()` (`lines 154-165`).

### 1.2 `AndroidKeystoreKekProvider`
- **File:** `core-security/src/main/java/com/theperfect/core/security/AndroidKeystoreKekProvider.kt`
- **`AndroidKeystoreKekProvider` (`lines 79-200`):**
  - `requiresUserAuthentication = true` (`line 83`), `DEFAULT_KEY_ALIAS = "com.theperfectfilemanager.vault.kek.v1"` (`line 197`), `KEYSTORE_WRAP_AAD = "the_perfect_vault_dek_v1|keystore"` (`line 198`).
  - `generateAuthBoundKey()` (`lines 90-115`): AES-256, `BLOCK_MODE_GCM`, `ENCRYPTION_PADDING_NONE`, `setRandomizedEncryptionRequired(true)` (`line 99`), `setUserAuthenticationRequired(true)` (`line 100`), `setInvalidatedByBiometricEnrollment(true)` (`line 101`).
    - **API 30+ (`lines 103-107`):** `setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)`.
    - **API 26–29 (`lines 108-111`):** `@Suppress("DEPRECATION") setUserAuthenticationValidityDurationSeconds(-1)`.
  - `createEncryptCipher()` (`lines 130-138`) and `createDecryptCipher(iv)` (`lines 140-155`) catch `KeyPermanentlyInvalidatedException` and rethrow `KeystoreKeyInvalidatedException` (`lines 44-47`).
  - `wrapDek` (`lines 157-173`) and `unwrapDek` (`lines 175-193`) bind `KEYSTORE_WRAP_AAD`, check `wrapped.keyAlias == keyAlias`, and throw `VaultTamperException` on `AEADBadTagException` or decrypted DEK length mismatch.

### 1.3 `PassphraseKeyWrapper` & `PassphrasePolicy`
- **File:** `core-security/src/main/java/com/theperfect/core/security/PassphrasePolicy.kt`
- **`PassphrasePolicy` (`lines 21-95`):** Enforces min length `12` (`line 22`), rejects digits-only PINs (`lines 40-45`), requires >= `4` distinct characters (`lines 61-66`), rejects >50% single-char repetition (`lines 67-72`), and rejects >= `3` consecutive sequential characters (`lines 73-94`). Validation runs only on creation/rotation, never on unlock.
- **`PassphraseKeyWrapper` (`lines 139-245`):**
  - `KDF_ALGORITHM = "PBKDF2WithHmacSHA256"` (`line 239`), `DEFAULT_ITERATIONS = 600_000` (`line 240`, assistant default per `docs/OWNER_DECISIONS.md:59`), `MIN_ITERATIONS_FLOOR = 10_000` (`line 241`), `SALT_BYTES = 16` (`line 242`), `PASSPHRASE_WRAP_AAD = "the_perfect_vault_dek_v1|passphrase"` (`line 243`).
  - `wrapDek` (`lines 149-180`) and `unwrapDek` (`lines 182-222`) wrap/unwrap the 32-byte Master DEK with AES-256-GCM, map `AEADBadTagException` to `VaultPassphraseMismatchException` (`lines 130-133, 210-212`), and wipe passphrase `CharArray` and derived key `ByteArray` in `finally` blocks.

### 1.4 `PersistedVaultLockoutController` & `FileLockoutStateStore`
- **File:** `core-security/src/main/java/com/theperfect/core/security/VaultLockoutController.kt`
- **`FileLockoutStateStore` (`lines 26-84`):** Persists `failed_attempts`, `lock_start_elapsed_ms`, and `lock_duration_ms` atomically to `appContext.noBackupFilesDir/vault_security/lockout_state.properties` (wired at `AppGraph.kt:131-133`).
- **`PersistedVaultLockoutController` (`lines 95-205`):**
  - Uses monotonic `SystemClock.elapsedRealtime()` (`line 97`), conservatively re-applies `lockDurationMs` on reboot (`nowElapsedMs < startElapsed`, `lines 117-127`), and hardcodes `autoWipeEnabled = false` (`lines 113, 136, 155`).
  - Cooldown curve (`computeCooldownMs`, `lines 195-203`): 1–4 failures → `0ms` (`FREE_ATTEMPTS_BEFORE_COOLDOWN = 4`, `line 192`); 5th → `30s`; 6th → `60s`; 7th → `120s`; 8th → `300s`; 9th → `900s`; 10th+ → `30m` (`MAX_COOLDOWN_MS`, `line 193`).

### 1.5 `VaultSessionController`
- **File:** `feature-vault/src/main/java/com/theperfect/feature/vault/VaultSessionController.kt`
- **Domain states (`core-model/.../VaultSecurityModels.kt:38-56`):** `VaultState.Uninitialized`, `VaultState.Locked(hasKeystoreWrap, hasPassphraseWrap, lockoutStatus)`, `VaultState.Unlocked(authMethod, unlockedAtElapsedMs, lastActivityElapsedMs)`, and `VaultState.RecoveryRequired(reason)`.
- **Keystore methods already present (`VaultSessionController.kt`):**
  - `prepareKeystoreEnrollmentCipher()` (`line 68`)
  - `initializeWithAuthenticatedKeystoreCipher(...)` (`lines 70-81`)
  - `prepareKeystoreUnlockCipher(...)` (`lines 96-110`) — catches `KeystoreKeyInvalidatedException` and transitions to `RecoveryRequired` if no passphrase wrap exists, or keeps `Locked` if passphrase recovery is available.
  - `unlockWithAuthenticatedKeystoreCipher(...)` (`lines 112-118`)
  - `rewrapKeystoreAfterUnlock(...)` (`lines 128-135`)
  - `reportHardwareBiometricLockout(permanent)` (`lines 137-138`)
- **Inactivity auto-lock:** `DEFAULT_IDLE_TIMEOUT_MS = 5 min` (`line 332`), initialized from `settingsPreferenceStore.readAutoLockTimeout().toMillis()` (`AppGraph.kt:143`) and updated live via `updateIdleTimeoutMs(...)` (`lines 190-202`, called by `SettingsUiViewModel` via `AppGraph.kt:190-192`).

### 1.6 B2 Unlock UI, Host Activity & Build Configuration
- **`VaultUiViewModel` (`feature-vault/src/main/java/com/theperfect/feature/vault/VaultUiViewModel.kt:105-725`):**
  - Only exposes `setupPassphrase` (`lines 172-215`, calls `sessionController.initializeWithPassphraseOnly`) and `unlockWithPassphrase` (`lines 221-315`, calls `sessionController.unlockWithPassphrase`).
  - Already defines `VaultUiError.KeystoreInvalidated` (`line 64`) and `VaultUiError.HardwareBiometricLockout` (`lines 66-68`), but exposes **no** biometric enrollment, biometric unlock, or existing-vault Keystore migration actions yet.
- **`VaultScreen` (`app/src/main/java/com/theperfectfilemanager/VaultScreen.kt:67-851`):**
  - `VaultSetupContent` (`lines 127-261`): Passphrase + confirm fields and `Create Vault` button only.
  - `VaultLockedContent` (`lines 264-361`): Receives only `vaultState.lockoutStatus` (`line 97`), ignoring `vaultState.hasKeystoreWrap` and `vaultState.hasPassphraseWrap`; renders only passphrase input + `Unlock Vault` button.
  - `VaultRecoveryContent` (`lines 743-791`): Renders static recovery error card (`KEYSTORE_KEY_PERMANENTLY_INVALIDATED_NO_PASSPHRASE` / `CORRUPTED_KEY_ENVELOPE`).
  - `VaultErrorBanner` (`lines 794-838`): Already renders strings for `KeystoreInvalidated` (`line 813`) and `HardwareBiometricLockout` (`line 814`).
- **`AppShell.kt` (`app/src/main/java/com/theperfectfilemanager/AppShell.kt:323-371`):** `VaultDestination` applies `WindowManager.LayoutParams.FLAG_SECURE` while active (`lines 330-339`), calls `vaultViewModel.refreshState()` (`lines 341-343`), and wires only `onSetupPassphrase` and `onUnlockWithPassphrase` (`lines 347-352`).
- **`MainActivity.kt` (`app/src/main/java/com/theperfectfilemanager/MainActivity.kt:14`):** Currently subclasses `ComponentActivity()`, **not `FragmentActivity`**. `androidx.biometric.BiometricPrompt` requires a `FragmentActivity` (or `Fragment`) host.
- **Dependencies & Manifest (`gradle/libs.versions.toml:1-49`, `app/build.gradle.kts:74-102`, `app/src/main/AndroidManifest.xml:1-30`):** `androidx.biometric` is not present in the catalog or any module; `app/src/main/AndroidManifest.xml` declares only `MANAGE_EXTERNAL_STORAGE` (enforced by `ManifestSecurityPolicyTest.kt:39-51`).

---

## 2. Target Biometric & Device Credential Unlock Architecture

Every default engineering choice below is explicitly labeled **`assistant default`**; items affecting data-loss risk, product security policy, or dependencies are additionally flagged for owner approval in Sections 9 and 10.

### 2.1 Primary Unlock Path (`BIOMETRIC_STRONG`) & Secondary Path (`DEVICE_CREDENTIAL`)
- **Primary path (`assistant default`):** `androidx.biometric.BiometricPrompt` configured with `BiometricManager.Authenticators.BIOMETRIC_STRONG` (Class 3 biometric hardware) bound cryptographically to `BiometricPrompt.CryptoObject(cipher)` where `cipher` is initialized by `AndroidKeystoreKekProvider`.
- **Secondary fallback (`assistant default`):** System `BiometricManager.Authenticators.DEVICE_CREDENTIAL` (OS lock-screen PIN, pattern, or password). **No separate app-PIN will be created** (consistent with `OD-05`).
- **Critical API 30+ vs API 26–29 Platform Boundary (`assistant default` — see Owner Approval #2):**
  - **API 30+ (Android 11–16):** `PromptInfo.Builder().setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)` is natively supported **together with `CryptoObject`** when the Keystore key uses `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG or AUTH_DEVICE_CREDENTIAL)` (`AndroidKeystoreKekProvider.kt:103-107`). No negative button may be set when `DEVICE_CREDENTIAL` is enabled; the system prompt itself provides the "Use PIN/Pattern/Password" fallback button, and a separate "Unlock with recovery passphrase" button remains available on `VaultLockedContent`.
  - **API 26–29 (Android 8.0–10):** `androidx.biometric.BiometricPrompt` throws `IllegalArgumentException` if `DEVICE_CREDENTIAL` is combined with `CryptoObject` on API < 30, and `setUserAuthenticationValidityDurationSeconds(-1)` (`AndroidKeystoreKekProvider.kt:110`) only unlocks via `BIOMETRIC_STRONG` `CryptoObject`. Therefore, on API 26–29 (`assistant default`):
    - If strong biometric hardware is enrolled (`canAuthenticate(BIOMETRIC_STRONG) == BIOMETRIC_SUCCESS`), prompt uses `BIOMETRIC_STRONG` + `CryptoObject` with negative button `"Use recovery passphrase"`.
    - If no strong biometric is enrolled on API 26–29 (or user taps the negative button), unlock falls back to the **recovery passphrase** (PBKDF2 path) — never an unauthenticated Keystore key and never a standalone app-PIN.
- **Host Activity (`assistant default`):** Change `MainActivity` (`MainActivity.kt:14`) from `ComponentActivity()` to `FragmentActivity()` (available transitively once `androidx.biometric` is approved; Compose `setContent` and `enableEdgeToEdge()` remain unchanged and no `AppCompatActivity` theme migration is needed).
- **UI Presentation (`assistant default`):**
  - When `VaultState.Locked(hasKeystoreWrap = true, ...)`: show a primary `"Unlock with Biometrics / Device Lock"` button (auto-launch optional or tap-to-unlock — `assistant default`: tap-to-unlock first, or single auto-prompt once per entry when not locked out, without infinite retry loops) AND a secondary collapsible/button path `"Unlock with Recovery Passphrase"` when `hasPassphraseWrap == true`.
  - When `VaultState.Locked(hasKeystoreWrap = false, hasPassphraseWrap = true, ...)`: show passphrase unlock UI plus, after unlock, a non-destructive card to enable biometric/device-lock unlock (migration flow in Section 6).

### 2.2 Keystore KEK Parameters
- Keep the existing `AndroidKeystoreKekProvider.generateAuthBoundKey()` configuration (`AndroidKeystoreKekProvider.kt:90-115`) as the **`assistant default`**:
  - Algorithm: `AES` 256-bit, `GCM/NoPadding`, `setRandomizedEncryptionRequired(true)`.
  - User authentication: `setUserAuthenticationRequired(true)`.
  - Per-use authentication: `timeout = 0` on API 30+ (`setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG or AUTH_DEVICE_CREDENTIAL)`), `validityDurationSeconds = -1` on API 26–29.
  - Biometric enrollment invalidation: `setInvalidatedByBiometricEnrollment(true)`.
  - Binding AAD: `"the_perfect_vault_dek_v1|keystore"` (`AndroidKeystoreKekProvider.kt:198`).
  - Hardware backing (`assistant default`): Use default TEE-backed `AndroidKeyStore` without forcing `setIsStrongBoxBacked(true)` (avoids `StrongBoxUnavailableException` fragmentation across devices; StrongBox opt-in with TEE fallback can be evaluated separately).
- **Key hygiene on failed enrollment (`assistant default`):** If `prepareKeystoreEnrollmentCipher()` generates a new KEK alias and the user cancels `BiometricPrompt` before `wrapDek` runs on an uninitialized or passphrase-only vault, delete the unused KEK alias (`keystoreKekProvider.deleteKey()`) only when no persisted `ks.*` envelope references it, so no orphaned Keystore entry remains.

---

## 3. Passphrase Retention as Recovery Path (**OWNER APPROVAL REQUIRED**)

> **OWNER APPROVAL REQUIRED (Data-Loss Risk Decision):**
> Passphrase support will **NOT** be removed. The existing PBKDF2-HMAC-SHA256 (`600,000` iterations, `PassphrasePolicy.kt:239-240`) path remains as a separate recovery envelope (`pw.*`) wrapping the same 32-byte Master DEK alongside the Keystore envelope (`ks.*`).

- **Proposed policy (`assistant default` — requires explicit owner sign-off):**
  - **Mandatory recovery passphrase during new Vault setup:** When creating a new Vault, the user creates a strong recovery passphrase (`PassphrasePolicy.validate`, >= 12 chars, no digits-only PIN) **and** can immediately bind Biometric / Device Credential unlock (writing both `ks.*` and `pw.*` via `VaultKeyManager.initializeWithAuthenticatedKeystoreCipher(cipher, passphrase)`).
  - **Why this requires owner decision:**
    - If recovery passphrase is **mandatory** (recommended `assistant default`), changing fingerprints, wiping biometrics, or a Keystore invalidation event **never** causes permanent vault data loss as long as the user remembers their recovery passphrase.
    - If the owner prefers **biometric-only setup without a passphrase** as an option, any biometric enrollment change or OS Keystore reset will permanently destroy access to all vault files (unless an external Phase 4 encrypted backup exists).
  - **Passphrase removal (`assistant default`):** Do **not** allow deleting the recovery passphrase wrap once set (only rotating it via `setOrRotatePassphraseWithActiveHandle`), unless the owner explicitly approves a biometric-only mode with an irreversible-data-loss acknowledgment.

---

## 4. Failure, Credential-Loss & Recovery Matrix

| Scenario | Passphrase Recovery Configured (`hasPassphraseWrap = true`) | No Passphrase Configured (`hasPassphraseWrap = false`) |
|---|---|---|
| **Fingerprint added or removed** (`setInvalidatedByBiometricEnrollment(true)` triggers `KeyPermanentlyInvalidatedException`) | `prepareKeystoreUnlockCipher()` catches `KeystoreKeyInvalidatedException` (`VaultSessionController.kt:100-108`), stays in `VaultState.Locked`, surfaces `VaultUiError.KeystoreInvalidated`. User taps **"Unlock with Recovery Passphrase"**, enters passphrase to open the vault, and is offered **"Re-enable Biometric Unlock"** which calls `prepareKeystoreEnrollmentCipher()` → `BiometricPrompt` → `rewrapKeystoreAfterUnlock(...)` (`VaultSessionController.kt:128-135`). **Zero data lost.** | `prepareKeystoreUnlockCipher()` transitions to `VaultState.RecoveryRequired(KEYSTORE_KEY_PERMANENTLY_INVALIDATED_NO_PASSPHRASE)` (`VaultSessionController.kt:101-104`). Existing vault data **cannot be decrypted**. Only options: restore from a future external encrypted backup (Phase 4) or explicitly reset the vault. |
| **Device PIN / Pattern / Password changed (kept non-empty)** | On Android, changing an existing screen lock normally preserves `AUTH_DEVICE_CREDENTIAL` keys, though OEM/OS edge cases may invalidate Keystore keys (`NOT VERIFIED on device`). If valid, unlock succeeds with new device credential; if invalidated, recovery passphrase unlocks the vault and re-wraps the KEK. **Zero data lost.** | If OS preserves the Keystore key, new device credential unlocks the vault. If OS invalidates the key, vault enters `RecoveryRequired` and local data is permanently unrecoverable without an external backup. |
| **Device lock screen removed completely (set to "None" / "Swipe")** | Android Keystore deletes or permanently invalidates all `setUserAuthenticationRequired(true)` keys. Vault stays unlockable via **recovery passphrase**; once the user re-enables a device lock, they can re-wrap the KEK. **Zero data lost.** | Keystore key is destroyed by Android OS. Local vault data is **permanently unrecoverable** (zero backdoors). |
| **Biometric sensor fails / temporary or permanent hardware lockout** (`BIOMETRIC_ERROR_LOCKOUT` / `BIOMETRIC_ERROR_LOCKOUT_PERMANENT`) | App calls `reportHardwareBiometricLockout(permanent)` (`VaultSessionController.kt:137-138`) and shows `VaultUiError.HardwareBiometricLockout`. On API 30+, user can use `DEVICE_CREDENTIAL` in the system prompt or unlock immediately with **recovery passphrase** (unless app lockout cooldown is active). | On API 30+, user can unlock via `DEVICE_CREDENTIAL` (if OS allows). On API 26–29 or if device credential also fails, user must wait for OS lockout reset / re-authenticate device lock screen. |
| **Both biometric/device credential invalidated AND recovery passphrase forgotten** | **Data is permanently unrecoverable.** Zero backdoors, zero cloud escrow, zero support reset (`docs/VAULT_RECOVERY_POLICY.md:30, 37`). User can only restore from an external backup whose passphrase they know, or perform an explicit, destructive **Reset Vault** action (requires owner confirmation before adding destructive reset UI). | Same: **data is permanently unrecoverable** without a known-passphrase external backup. |

---

## 5. Lockout & Auto-Lock Timing Invariants

- **Persisted lockout (`assistant default` — unchanged):**
  - `PersistedVaultLockoutController` (`VaultLockoutController.kt:95-205`) remains the single authoritative app-level lockout gate for **both** biometric/device-credential unwrap attempts and passphrase attempts.
  - Before launching `BiometricPrompt` (`VaultUiViewModel` pre-check), query `sessionController.refreshState()`; if `lockoutStatus.isLockedOut == true`, **do not launch `BiometricPrompt`** and display the existing `VaultLockoutBanner` (`VaultScreen.kt:364-441`) with remaining cooldown.
  - **BiometricPrompt error mapping (`assistant default`):**
    - `ERROR_USER_CANCELED`, `ERROR_NEGATIVE_BUTTON`, `ERROR_CANCELED`: user backed out cleanly → **do not** increment `PersistedVaultLockoutController` failed attempts.
    - `ERROR_LOCKOUT` (`permanent = false`) and `ERROR_LOCKOUT_PERMANENT` (`permanent = true`): call `sessionController.reportHardwareBiometricLockout(permanent)` → surfaces `VaultUiError.HardwareBiometricLockout` without modifying `autoWipeEnabled = false`.
    - `onAuthenticationFailed()` (single wrong finger while prompt stays open): handled by OS biometric counter; app does not double-count mid-prompt (`assistant default`).
    - Unexpected cipher/tag failure during `unlockWithAuthenticatedKeystoreCipher` (`VaultKeyManager.kt:313-321`): increments `PersistedVaultLockoutController` as already implemented.
  - Successful unlock via **either** `KEYSTORE_AUTH_BOUND` or `PASSPHRASE_KDF` calls `lockoutController.recordSuccessfulUnlock()` (`VaultKeyManager.kt:299, 350`), resetting `failedAttempts = 0`.
  - `autoWipeEnabled` remains **`false`** permanently.
- **Auto-lock inactivity timing (`assistant default` — unchanged):**
  - `VaultSessionController.DEFAULT_IDLE_TIMEOUT_MS` (`5 min`, `VaultSessionController.kt:332`), `SettingsPreferenceStore.readAutoLockTimeout()` (`AppGraph.kt:143`), and `SettingsUiViewModel.selectAutoLockTimeout` → `vaultSessionController.updateIdleTimeoutMs(...)` (`AppGraph.kt:190-192`) remain completely untouched.
  - Unlocking via `KEYSTORE_AUTH_BOUND` enters the exact same `activateUnlockedSession(...)` (`VaultSessionController.kt:243-275`) with identical monotonic `lastActivityElapsedMs` tracking, `FLAG_SECURE` handling (`AppShell.kt:330-339`), and immediate key wipe on timeout/lock.

---

## 6. Step-by-Step Migration Plan for Existing Passphrase-Only Vaults

Existing vaults created under Item B2 have `key_envelopes.properties` containing `pw.*` only (`hasKeystoreWrap = false`, `hasPassphraseWrap = true`), an encrypted SQLCipher DB (`the_perfect_vault.db`), and encrypted `.tpvb` blobs under `filesDir/vault/`. Because both envelopes wrap the **exact same 32-byte Master DEK**, **zero database rows and zero `.tpvb` blobs are re-encrypted, moved, or deleted.**

| Step | Action | Data-Safety Guarantee | Verification Check After Step |
|---|---|---|---|
| **Step 0 — Pre-flight inspection** | On Vault screen entry, `VaultSessionController.refreshState()` reads `key_envelopes.properties` via `FileVaultKeyEnvelopeStore.read()`. | Read-only. | Confirm `VaultState.Locked(hasKeystoreWrap = false, hasPassphraseWrap = true, ...)`. Confirm `key_envelopes.properties` contains `pw.*` and no `ks.*`. |
| **Step 1 — Unlock with existing passphrase** | User unlocks Vault normally via `VaultUiViewModel.unlockWithPassphrase(...)`. | Existing `pw.*` envelope, SQLCipher DB, and `.tpvb` blobs untouched. | Confirm `VaultState.Unlocked(authMethod = PASSPHRASE_KDF)`, active `VaultKeyHandle` holds original 32-byte Master DEK, and existing vault items load & decrypt cleanly. |
| **Step 2 — Capability check & user opt-in** | While unlocked, show a non-blocking banner/card (`"Enable Biometric / Device Lock Unlock"`). Query `BiometricManager.canAuthenticate(...)` (API 30+: `BIOMETRIC_STRONG or DEVICE_CREDENTIAL`; API 26–29: `BIOMETRIC_STRONG`). | No Keystore or file mutation if device lacks enrollment or user dismisses. | Confirm button is enabled only when capability returns `BIOMETRIC_SUCCESS`; otherwise show honest status (e.g., no screen lock or biometrics enrolled). |
| **Step 3 — Generate KEK & authenticate encrypt `Cipher`** | User taps enable → call `sessionController.prepareKeystoreEnrollmentCipher()` (`VaultSessionController.kt:68`) → launch `BiometricPrompt.authenticate(promptInfo, CryptoObject(encryptCipher))`. | If user cancels or auth fails, **do not write** `key_envelopes.properties`; delete the unused KEK alias (`keystoreKekProvider.deleteKey()`) since `ks.*` is not persisted yet (`assistant default`). | On cancel/error: verify `FileVaultKeyEnvelopeStore.read()` still has `keystoreWrappedDek == null` and `passphraseWrappedDek != null`, and vault remains usable. |
| **Step 4 — Atomic dual-envelope write** | In `onAuthenticationSucceeded(result)`, pass `result.cryptoObject.cipher` to `sessionController.rewrapKeystoreAfterUnlock(cipher)` (`VaultSessionController.kt:128-135`), which calls `VaultKeyManager.rewrapKeystoreWithActiveHandle` (`VaultKeyManager.kt:373-386`). | Copies existing `pw.*` wrap verbatim (`existing.copy(keystoreWrappedDek = newKsWrap)`), writes `.key_envelopes.properties.tmp`, and commits via `moveFileAtomicallyWithFallback`. Master DEK copy wiped in `finally`. Zero DB or `.tpvb` files modified or deleted. | Verify `FileVaultKeyEnvelopeStore.read()` returns **both** `keystoreWrappedDek != null` AND `passphraseWrappedDek != null` (with original `pw.salt`/`pw.iv`/`pw.ct` byte-for-byte unchanged). |
| **Step 5 — Lock & round-trip verify both paths** | Lock the vault (`vaultViewModel.lock()`). | Session closed and in-memory keys wiped. | (a) Confirm `VaultState.Locked(hasKeystoreWrap = true, hasPassphraseWrap = true)`. (b) Unlock via BiometricPrompt → confirm `VaultState.Unlocked(authMethod = KEYSTORE_AUTH_BOUND)` and existing vault note preview matches original plaintext/SHA-256. (c) Lock again and unlock via recovery passphrase → confirm `VaultState.Unlocked(authMethod = PASSPHRASE_KDF)` and identical vault items remain intact. |
| **Step 6 — Post-invalidation re-migration (ongoing)** | If a future biometric enrollment change invalidates `ks.*`, user unlocks via recovery passphrase (Step 1) and repeats Steps 3–5 to overwrite only `ks.*` with a new KEK wrapping the same Master DEK. | `pw.*`, DB, and `.tpvb` blobs untouched. | Confirm `keystoreWrappedDek` updated with fresh IV/ciphertext, `passphraseWrappedDek` unchanged, and biometric unlock works again. |

---

## 7. Required Dependency & Manifest Impact (**Dependency Approval Needed**)

> **DEPENDENCY APPROVAL NEEDED — NOT ADDED IN ITEM U1:**
> Do **not** edit `gradle/libs.versions.toml` or any `build.gradle.kts` until owner approves.

| Artifact | Proposed Version | License | Target Module(s) | Status |
|---|---|---|---|---|
| `androidx.biometric:biometric` | `1.1.0` (`assistant default`, latest stable release) | Apache-2.0 | `:app` *(and optionally `:feature-vault` only if prompt launcher lives there; `assistant default`: keep `BiometricPrompt` Android UI bridge in `:app` so `:feature-vault` stays pure-Kotlin JVM-testable)* | **Dependency approval needed** |

### Secondary / Transitive Notes
- **`androidx.biometric:biometric-ktx`:** Not required (`assistant default`; avoids unnecessary extra artifact).
- **Transitive `androidx.fragment:fragment`:** Pulled in by `androidx.biometric:biometric`, providing `FragmentActivity` so `MainActivity` (`MainActivity.kt:14`) can migrate from `ComponentActivity` to `FragmentActivity`.
- **Merged APK Permissions:** `androidx.biometric:biometric` merges two **normal install-time** Android permissions into the merged APK manifest (`android.permission.USE_BIOMETRIC` on API 28+ and `android.permission.USE_FINGERPRINT` for API 26–27 compatibility). Neither is a dangerous runtime permission, and `app/src/main/AndroidManifest.xml` does not need manual edits (so `ManifestSecurityPolicyTest.kt:39-51` continues passing), **but `docs/PERMISSIONS.md` and `docs/DATA_MAP.md` must be updated in the implementation PR** to document both merged permissions accurately.
- **Zero network permissions or network calls** are introduced.

---

## 8. Test Plan

### 8.1 Automated JVM Unit Tests (Using Fakes — Verifiable in CI / Sandbox)
Using a pure-Kotlin `BiometricAuthGateway` interface (`assistant default`) and existing `FakeKeystoreKekProvider` / `InMemoryVaultKeyEnvelopeStore` / `InMemoryLockoutStateStore`:
1. **New vault dual-wrap setup:** `initializeWithAuthenticatedKeystoreCipher(cipher, passphrase)` stores both `ks.*` and `pw.*`, rejects weak passphrases, and unlocks with `VaultAuthMethod.KEYSTORE_AUTH_BOUND`.
2. **Primary biometric unlock path:** `prepareKeystoreUnlockCipher()` → fake `BiometricAuthGateway` success → `unlockWithAuthenticatedKeystoreCipher()` opens session, loads catalog items, resets failed attempts to `0`.
3. **Cancel vs failure lockout behavior:** Prompt cancellation (`ERROR_USER_CANCELED` / `ERROR_NEGATIVE_BUTTON`) leaves `failedAttempts` unchanged; cipher unwrap failure increments `PersistedVaultLockoutController` and persists across ViewModel recreation; active cooldown blocks launching `BiometricPrompt`.
4. **Hardware lockout surfacing:** `ERROR_LOCKOUT` (`permanent = false`) and `ERROR_LOCKOUT_PERMANENT` (`permanent = true`) map to `VaultUiError.HardwareBiometricLockout` without toggling `autoWipeEnabled`.
5. **Key invalidation recovery:** Fake `KeystoreKekProvider` throwing `KeystoreKeyInvalidatedException` keeps `VaultState.Locked` with `VaultUiError.KeystoreInvalidated` when `hasPassphraseWrap = true`, allows passphrase unlock, and transitions to `VaultState.RecoveryRequired(KEYSTORE_KEY_PERMANENTLY_INVALIDATED_NO_PASSPHRASE)` when `hasPassphraseWrap = false`.
6. **Existing passphrase-only vault migration:** Start with `initializeWithPassphraseOnly`, create encrypted note, run migration (`prepareKeystoreEnrollmentCipher` + `rewrapKeystoreAfterUnlock`), verify:
   - Cancel mid-prompt leaves `ks.* == null`, `pw.*` unchanged, and deletes unused KEK alias.
   - Successful migration keeps `pw.*` intact, adds `ks.*`, and decrypts the pre-existing encrypted note via **both** biometric unlock and recovery passphrase unlock with identical plaintext/SHA-256.
7. **API-level authenticator selection:** Pure unit test verifying API 30+ requests `BIOMETRIC_STRONG or DEVICE_CREDENTIAL` with `CryptoObject`, while API 26–29 requests `BIOMETRIC_STRONG` only with `CryptoObject` and negative recovery-passphrase button.
8. **Auto-lock invariance:** Confirm `KEYSTORE_AUTH_BOUND` unlocked session auto-locks at the exact configured `currentIdleTimeoutMs` and wipes `VaultKeyHandle`, `items`, and `decryptedPreview`.

### 8.2 Explicitly `NOT VERIFIED on device`
The following cannot be verified in JVM unit tests or headless CI and **must remain marked `NOT VERIFIED on device`** until executed on physical Android hardware across API 26–36:
- Real TEE / StrongBox Android Keystore key generation, `CryptoObject` binding, and `BiometricPrompt` UI presentation.
- Enrolling a new fingerprint or removing all fingerprints on device to confirm real `KeyPermanentlyInvalidatedException` firing and passphrase recovery + re-wrap end-to-end.
- Changing or removing the device PIN / pattern / password on device to observe real OEM Keystore invalidation and `DEVICE_CREDENTIAL` fallback behavior.
- Real OS hardware biometric lockout timing (`BIOMETRIC_ERROR_LOCKOUT` 30-second sensor timer and `BIOMETRIC_ERROR_LOCKOUT_PERMANENT`) interacting with app-level `PersistedVaultLockoutController` and background/foreground `FLAG_SECURE` transitions.

---

## 9. Owner Approval Items

The following policy and product decisions require explicit owner sign-off before coding Item U2:

1. **Recovery Passphrase Requirement (Section 3):** Confirm whether a strong recovery passphrase is **mandatory** for every new vault (`assistant default`, prevents permanent data loss on biometric invalidation) OR whether an optional **biometric-only** vault mode (with explicit irreversible data-loss risk) should also be allowed. Also confirm that removing an existing recovery passphrase remains disabled.
2. **API 26–29 `DEVICE_CREDENTIAL` Fallback Boundary (Section 2.1):** Because Android API 26–29 cannot bind `DEVICE_CREDENTIAL` to a `CryptoObject` (`validityDurationSeconds = -1`), confirm the `assistant default` for API 26–29: use `BIOMETRIC_STRONG` + `CryptoObject` when biometrics are enrolled and fall back to **recovery passphrase** (no separate app-PIN, no weakened timeout-based Keystore key) when biometrics are absent/unavailable.
3. **Biometric Prompt Trigger UX (Section 2.1):** Confirm whether opening a locked Vault should auto-show `BiometricPrompt` once per screen entry (when not locked out) or require tapping an explicit `"Unlock with Biometrics / Device Lock"` button (`assistant default`: explicit button or single non-looping auto-prompt).
4. **Destructive "Reset Vault" Action in `RecoveryRequired` (Section 4):** Confirm whether `VaultRecoveryContent` (`VaultScreen.kt:743-791`) should stay read-only/informational in U2 or include a double-confirmed destructive **"Erase & Reset Vault"** button when both biometric KEK and recovery passphrase are lost.
5. **StrongBox Hardware Keystore Policy (Section 2.2):** Confirm keeping default TEE-backed `AndroidKeyStore` (`assistant default`) vs probing StrongBox (`setIsStrongBoxBacked(true)` on API 28+ with TEE fallback).
6. **Existing `OD-05` Written Confirmation:** Record written owner confirmation for the `PBKDF2WithHmacSHA256` (`600,000` iterations) assistant default already tracked in `docs/OWNER_DECISIONS.md:59`.

---

## 10. Dependency Approval List

1. **`androidx.biometric:biometric:1.1.0`** (Apache-2.0, pinned in `gradle/libs.versions.toml`, added to `:app`) — **dependency approval needed** before implementation.
   - Brings transitive `androidx.fragment:fragment` (allows `MainActivity` to extend `FragmentActivity` as required by `BiometricPrompt`).
   - Merges normal install-time permissions `android.permission.USE_BIOMETRIC` and `android.permission.USE_FINGERPRINT` into the merged APK manifest (`docs/PERMISSIONS.md` and `docs/DATA_MAP.md` to be updated alongside the dependency addition).
