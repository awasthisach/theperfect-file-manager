# Vault Recovery Policy (OD-05) — The Perfect

> Scope: Policy documentation for `OD-05` governing Phase 2 (`core-security`, `feature-vault`) implementation.
> Status: **ACTIVE — OWNER APPROVED DELEGATED DEFAULTS FOR PHASE 2 (2026-12-06); sandbox-verified on JVM, Android Keystore hardware/TEE runtime remains `NOT VERIFIED`.**

---

## 1. Threat Model & Key Binding (`OD-05`)

- A **compromised app process** is explicitly in scope.
- Therefore, the Vault Data Encryption Key (DEK) and SQLCipher database key **must** be wrapped by an Android Keystore Key Encryption Key (KEK) configured with `setUserAuthenticationRequired(true)` (bound to Strong Biometric or Device Credential via `BiometricPrompt` + `CryptoObject`).
- A **4–6 digit PIN alone is prohibited** as a cryptographic gate.
- An optional **user passphrase** path (high-entropy passphrase derived via memory-hard KDF) may wrap an independent copy of the DEK for users who prefer passphrase unlock or cross-device encrypted backup portability.

---

## 2. Lockout Policy (Planned for Phase 2)

- Repeated failed unlock attempts trigger **persisted exponential backoff** (e.g., cooldown starting after 5 consecutive failures, escalating up to a bounded cap) stored outside volatile UI memory so killing/restarting the app cannot reset attempt counters.
- Hardware/OS biometric lockout (`BIOMETRIC_ERROR_LOCKOUT` / `BIOMETRIC_ERROR_LOCKOUT_PERMANENT`) is respected and surfaced honestly to the user.
- Auto-wipe on failed attempts is **disabled by default** to prevent accidental or malicious permanent data loss.

---

## 3. Recovery Scenarios & Honest Guarantees

| Scenario | What Happens | Recovery Path |
|---|---|---|
| **Biometric enrollment changes or `KeyPermanentlyInvalidatedException`** | Keystore invalidates the biometric-bound KEK. Raw encrypted DB and vault files remain unreadable by the invalidated key. | If the user configured a **Vault Passphrase** or exported an **Encrypted Backup** (Phase 4), they can recover by re-wrapping the DEK with the passphrase or restoring from backup. Otherwise, data cannot be decrypted and the user must explicitly reset the vault. |
| **User forgets Vault Passphrase (and has no valid biometric key)** | Zero backdoors exist; the app cannot bypass encryption or recover plaintext. | User can only restore from a previous backup whose passphrase they know, or explicitly erase and initialize a new vault. |
| **Device lost, factory-reset, or app uninstalled** | Because Android Auto Backup is disabled (`android:allowBackup="false"`) and Keystore keys are non-exportable, local vault data does not transfer automatically. | User restores on a new device from an explicit user-exported encrypted backup (local SAF archive or optional `drive.appdata` Google Drive backup in Phase 6). |

---

## 4. Non-Claims

- The app will **never** claim "password recovery via support", "zero-loss biometric recovery without passphrase/backup", or "cryptographic secure erase on flash storage".
