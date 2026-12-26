# Data Map — The Perfect

> Hard Rule: The in-app Privacy Policy (Phase 7) and this `DATA_MAP.md` must match 1:1 with zero placeholders before any Release Candidate.

## Current State (Synced With Version Catalog & Source)

### 1. Third-Party / Jetpack SDKs Included in Runtime APK
- AndroidX Core (`1.18.0`), Lifecycle (`2.8.7`), Activity Compose (`1.10.1`), Navigation Compose (`2.10.2`), Jetpack Compose BOM (`2024.09.00`) / Material 3 (`:app`).
- AndroidX Biometric (`androidx.biometric:biometric:1.4.0`, Apache-2.0, `:app`) — strictly on-device `BiometricPrompt` / `BiometricManager` bridge for auth-bound Android Keystore vault unlock (`OD-05`). Merges normal install-time permissions `android.permission.USE_BIOMETRIC` (API 28+) and `android.permission.USE_FINGERPRINT` (API 26–27 compatibility) into the merged APK manifest; never reads raw biometric templates and never transmits authentication data off-device. Hardware runtime status: **`NOT VERIFIED on device`**.
- AndroidX Room (`2.7.0`) + AndroidX SQLite (`2.5.0`) + Kotlinx Coroutines (`1.10.2`) (`:core-data`, `:core-model`).
- SQLCipher for Android (`net.zetetic:sqlcipher-android:4.22.0`) (`:core-data`) — strictly local native AES-256 SQLite library. Hardware runtime status: **`NOT VERIFIED on device`**.
- ML Kit Text Recognition (`com.google.mlkit:text-recognition:16.0.1`) (`:core-ocr`) — on-device Latin and Devanagari text recognition. Accuracy/latency on physical devices: **`NOT VERIFIED on device`**.
- AndroidX ExifInterface (`1.0.0`) — listed in `gradle/libs.versions.toml` (pending CVE/upgrade check).
- **Zero** analytics SDKs.
- **Zero** crash-reporting SDKs.
- **Zero** advertising SDKs.
- **Zero** active cloud/Firebase/HTTP networking SDKs.

### 2. Network Endpoints Contacted
- **None.** The `:app` manifest declares zero network permissions (no `INTERNET` permission) and initiates zero network connections.

### 3. Data Stored Locally on Device
- **Encrypted Database (`the_perfect_vault.db`, Room `SCHEMA_VERSION = 6` + SQLCipher):** 9 entities — `folders`, `vault_items` (including `is_trashed`, `trashed_at_epoch_ms`), `tags`, `item_tag_cross_ref`, `indexed_files`, `ocr_texts`, `embedding_vectors`, `index_checkpoints`, and `excluded_folders`. Database opens **only** via `EncryptedDatabaseFactory` with non-empty `DatabaseKeyMaterial` (`min 32 bytes`), WAL mode, and `PRAGMA foreign_keys = ON`. No legacy plaintext database fallback exists.
- **Vault Security Envelopes, Restore Journal & Lockout State (`noBackupFilesDir/vault_security/`):** Auth-bound Keystore wrapped DEK (`ks.*`), PBKDF2-HMAC-SHA256 (`600,000` iterations, `MIN_ITERATIONS_FLOOR = 600,000`) recovery passphrase wrapped DEK (`pw.*`), monotonic lockout counter (`lockout_state.properties`), and durable restore crash-recovery journal (`restore_journal.properties`). All writes use `fd.sync()` + atomic replace. Raw biometric templates are managed solely by the Android OS / TEE and never enter app storage.
- **Encrypted Vault Blobs (`filesDir/vault/`):** AEAD (AES-256-GCM) encrypted blob files (v1/v2 readers; v2 streaming writer).
- **Android Auto Backup / Device-to-Device Transfer:** Explicitly disabled (`android:allowBackup="false"`, plus `<exclude domain="..." path="." />` across all 5 domains in `backup_rules.xml` and `data_extraction_rules.xml`).

### 4. Data Leaving the Device
- **No automatic transfer by the app.** Manual backup writes a plain ZIP archive containing individually encrypted payloads (SQLCipher snapshot, AES-256-GCM blobs, passphrase-wrapped key envelope; Keystore wrap is never exported) to a user-selected SAF destination. If the selected destination is a **cloud-backed document provider**, that provider **may upload or sync** the backup under its own terms and privacy policy. The user chooses the destination; the app does not independently select or operate that provider.

---

## Implemented vs Planned Data Flows

| Data Type | Storage Location | Encryption | Leaves Device? | Status |
|---|---|---|---|---|
| Vault Keystore KEK / Passphrase wrap | Android Keystore (auth-bound) + `noBackupFilesDir/vault_security/key_envelopes.properties` | Hardware TEE/StrongBox where available (`NOT VERIFIED on device`) | Never (Keystore wrap stripped from backups) | Implemented (unit-tested); hardware `NOT VERIFIED` |
| Vault file blobs | `filesDir/vault/` | AEAD (AES-256-GCM) per file | Only via explicit user export or manual SAF backup | Implemented (unit-tested); device `NOT VERIFIED` |
| Local backup / restore archives | User-selected SAF destination (`:core-backup`, `:feature-vault`) | Plain ZIP container holding individually encrypted DB snapshot, blobs, and passphrase-wrapped envelope (ZIP entry names/metadata may remain visible) | Only if user chooses an external/cloud SAF provider | Implemented (unit-tested; crash journal + blob AEAD verification added) |
| On-device OCR text (Latin + Devanagari) | Strictly on-device ML Kit (`:core-ocr`) | Stored locally inside encrypted SQLCipher DB | Never | Implemented; physical-device accuracy `NOT VERIFIED` |
| On-device filename/metadata/OCR index; reserved embedding vectors | Local SQLCipher DB (`indexed_files`, `embedding_vectors`, `index_checkpoints`, `excluded_folders`) | SQLCipher AES-256; Vault roots excluded | Never | Filename/metadata/OCR indexing requires All-Files Access; SAF v1 is browsing-only. Semantic search is not wired. Revocation clears visible results and blocks new searches but leaves persisted encrypted index metadata until explicit index deletion/full Vault wipe; physical SD-card enumeration `NOT VERIFIED` |
| Optional Google Drive backups | Reserved module `:core-drive` only | Not wired in active UI | Not active in this build | **Planned / NOT ACTIVE** (`OD-09`, `OD-13`, `OD-14`) |
| Diagnostics / Logcat | Local device only | N/A | Never | Pending Phase 7 final release audit |
