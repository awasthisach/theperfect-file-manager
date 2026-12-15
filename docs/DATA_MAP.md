# Data Map — The Perfect

> Hard Rule: The in-app Privacy Policy (Phase 7) and this `DATA_MAP.md` must match 1:1 with zero placeholders before any Release Candidate.

## Phase 1 Current State (Verified Codebase)

### 1. Third-Party / Jetpack SDKs Included in Runtime APK
- AndroidX Core, Lifecycle, Activity Compose, Jetpack Compose UI / Material 3 (`:app`).
- AndroidX Biometric (`androidx.biometric:biometric:1.1.0`, Apache-2.0, `:app`) — strictly on-device `BiometricPrompt` / `BiometricManager` bridge for auth-bound Android Keystore vault unlock (`OD-05`). Merges normal install-time permissions `android.permission.USE_BIOMETRIC` (API 28+) and `android.permission.USE_FINGERPRINT` (API 26–27 compatibility) into the merged APK manifest; never reads raw biometric templates and never transmits authentication data off-device.
- AndroidX Room (`2.7.0`) + AndroidX SQLite (`2.5.0`) + Kotlinx Coroutines (`1.10.2`) (`:core-data`, `:core-model`).
- SQLCipher for Android (`net.zetetic:sqlcipher-android:4.6.1`) (`:core-data`) — strictly local native AES-256 SQLite library.
- **Zero** analytics SDKs.
- **Zero** crash-reporting SDKs.
- **Zero** advertising SDKs.
- **Zero** cloud/Firebase/HTTP networking SDKs.

### 2. Network Endpoints Contacted
- **None.** The app declares zero network permissions (no `INTERNET` permission) and initiates zero network connections.

### 3. Data Stored Locally on Device
- **Phase 1 Schema (`the_perfect_vault.db`, Room v2 + SQLCipher):** `folders`, `vault_items` (including `is_trashed`, `trashed_at_epoch_ms`), `tags`, and `item_tag_cross_ref`. Database is configured to open **only** via `EncryptedDatabaseFactory` with non-empty `DatabaseKeyMaterial` (`min 32 bytes`), WAL mode, and `PRAGMA foreign_keys = ON`. No legacy plaintext database fallback exists.
- **Vault Security Envelopes & Lockout State (`noBackupFilesDir/vault_security/`):** Auth-bound Keystore wrapped DEK (`ks.*`), PBKDF2-HMAC-SHA256 (`600,000` iterations) recovery passphrase wrapped DEK (`pw.*`), and monotonic lockout counter (`lockout_state.properties`). Raw biometric templates are managed solely by the Android OS / TEE and never enter app storage.
- **Android Auto Backup / Device-to-Device Transfer:** Explicitly disabled (`android:allowBackup="false"`, plus `<exclude domain="..." path="." />` across all domains in `backup_rules.xml` and `data_extraction_rules.xml`).

### 4. Data Leaving the Device
- **None.**

---

## Planned Data Flows (Phases 2–7, Not Yet Implemented)

| Data Type | Storage Location | Encryption | Leaves Device? | Phase / Dependency |
|---|---|---|---|---|
| Vault Keystore KEK / Passphrase wrap | Android Keystore (auth-bound) + app-private metadata (`core-security`) | Hardware TEE/StrongBox where available | Never | Phase 2 (`OD-05`) |
| Vault file blobs | App-private vault storage (`core-storage`) | AEAD (AES-256-GCM) per file | Only via explicit user export or encrypted backup | Phase 2 / 3 (`OD-04`) |
| Local backup archives | User-selected SAF destination (`core-backup`) | Authenticated encrypted archive | Only if user saves to external/cloud SAF provider | Phase 4 (`OD-14`: manual only, no scheduled cloud backup) |
| On-device OCR text (Latin + Devanagari) | Strictly on-device ML Kit (`core-ocr`) | Stored locally inside encrypted DB | Never | Phase 5 (`OD-19`, `OD-12`) |
| Optional Google Drive backups (`drive.appdata` only) | User's hidden app-private Google Drive `appDataFolder` (`googleapis.com`, TLS) + Keystore-encrypted local tokens (`core-drive`) | TLS in transit; encrypted payload | Only when user explicitly connects Google Drive and initiates upload | Phase 6 (`OD-09`, `OD-13`) |
| Diagnostics / Logcat | Local device only (debug builds); PII/paths/tokens redacted; debug logs off in release | N/A | Never | Phase 7 |
