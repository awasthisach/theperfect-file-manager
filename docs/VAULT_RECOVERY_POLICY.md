# Vault Recovery Policy (OD-05) — The Perfect

> Scope: Policy documentation for `OD-05` governing Phase 2 (`core-security`, `feature-vault`) implementation.
> Status: **ACTIVE — OWNER-DELEGATED INDUSTRY-STANDARD DEFAULTS APPROVED (2026-12-22); JVM tests/CI are the software evidence, Android Keystore hardware/TEE runtime remains `NOT VERIFIED`.**

---

## 1. Threat Model & Key Binding (`OD-05`)

- A **compromised app process** is explicitly in scope.
- Therefore, the Vault Data Encryption Key (DEK) and SQLCipher database key **must** be wrapped by an Android Keystore Key Encryption Key (KEK) configured with `setUserAuthenticationRequired(true)` (bound to Strong Biometric or Device Credential via `BiometricPrompt` + `CryptoObject`).
- A **4–6 digit PIN alone is prohibited** as a cryptographic gate.
- An optional **user passphrase** path wraps an independent copy of the DEK using the implemented `PBKDF2WithHmacSHA256` KDF (600,000 iterations minimum) and AES-256-GCM. This is a portable JCA implementation and is **not memory-hard**. A future Argon2id migration must use versioned envelopes, preserve backward-compatible unlock, and pass Android memory/performance tests before adoption.

---

## 2. Lockout Policy (Implemented in Phase 2)

- Repeated failed unlock attempts trigger **persisted exponential backoff**: four attempts are allowed without cooldown; the fifth failure starts a 30-second cooldown, then 60 seconds, 2 minutes, 5 minutes, 15 minutes, and a 30-minute cap. State is stored outside volatile UI memory so killing/restarting the app cannot reset the attempt counter. Lockout state is app-private file-backed; clearing app data can reset it, so it is not equivalent to server-enforced or hardware-enforced throttling.
- Hardware/OS biometric lockout (`BIOMETRIC_ERROR_LOCKOUT` / `BIOMETRIC_ERROR_LOCKOUT_PERMANENT`) is respected and surfaced honestly to the user.
- Auto-wipe on failed attempts is **disabled by default** to prevent accidental or malicious permanent data loss.

---

## 3. Recovery Scenarios & Honest Guarantees

| Scenario | What Happens | Recovery Path |
|---|---|---|
| **Biometric enrollment changes or `KeyPermanentlyInvalidatedException`** | Keystore invalidates the biometric-bound KEK. Raw encrypted DB and vault files remain unreadable by the invalidated key. | If the user configured a **Vault Passphrase** or exported an **Encrypted Backup** (Phase 4), they can recover by re-wrapping the DEK with the passphrase or restoring from backup. Otherwise, data cannot be decrypted and the user must explicitly reset the vault. |
| **User forgets Vault Passphrase (and has no valid biometric key)** | Zero backdoors exist; the app cannot bypass encryption or recover plaintext. | User can only restore from a previous backup whose passphrase they know, or explicitly erase and initialize a new vault. |
| **Device lost, factory-reset, or app uninstalled** | Because Android Auto Backup is disabled (`android:allowBackup="false"`) and Keystore keys are non-exportable, local vault data does not transfer automatically. | User restores on a new device from an explicit user-exported encrypted local SAF archive. Google Drive backup is excluded from v1; `core-drive` is an unwired skeleton. |

---

## 4. Full Vault Wipe (Implemented in v1; PR #111)

- The user can initiate **Delete entire Vault** from the unlocked Vault screen and must confirm the destructive action.
- Before deletion, the app writes and fsyncs a durable wipe-intent marker. It serializes against restore staging/swap/recovery, quiesces backup staging/flush, closes the active Vault session, and blocks new unlock/setup operations.
- The wipe removes the encrypted database and SQLite sidecars (`-wal`, `-shm`, `-journal`), encrypted Vault blobs, backup/restore staging, restore journal and rollback siblings, atomic metadata temp files, key envelope, lockout state, and the Android Keystore KEK. Parent-directory changes are fsynced before the intent is cleared.
- A partial failure keeps the intent and leaves the Vault fail-closed. Startup retries the idempotent wipe **before** restore-journal recovery or Vault unlock.
- Explicitly exported backup archives outside app-private storage are not deleted. They remain user-controlled and can restore a Vault if the user still has the required passphrase.
- **Guarantee boundary:** this is application-level deletion and key invalidation, not forensic sanitization or physical flash zeroization. Physical process-kill/power-loss behavior and actual hardware Keystore invalidation remain `NOT VERIFIED` until device testing.

## 5. Non-Claims

- The app will **never** claim "password recovery via support", "zero-loss biometric recovery without passphrase/backup", or "cryptographic secure erase on flash storage".
