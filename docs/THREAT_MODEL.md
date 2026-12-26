# Threat Model (STRIDE) — The Perfect (`com.theperfectfilemanager`)

## Scope & Security Posture

The Perfect is a privacy-focused, offline-first Android file manager with an encrypted local vault, on-device OCR, local search, and local backup/restore. Optional Google Drive backup is **excluded from v1** (`OD-09` / `OD-13`; scheduled cloud backup is disabled per `OD-14`).

### Trust Boundaries
1. **TB-1: Untrusted External Storage / SAF / Incoming Files** → App-private sandbox (`core-storage`, `core-ocr`).
2. **TB-2: App Process & UI Layer** → Android Keystore / TEE / StrongBox (`core-security`).
3. **TB-3: App-Private Encrypted Storage** → Local Backup Archive & Restore Staging (`core-backup`).
4. **TB-4 (Deferred / Not in v1): Device Local Storage** → Google OAuth & Google Drive API over TLS (`core-drive` is an unwired skeleton).
5. **TB-5: App Sandbox** → Android OS Services (Auto Backup, Logcat, Recents screenshots, Clipboard, Intent sharing).

> Note: Owner-delegated industry-standard defaults under `OD-05` were approved on `2026-12-22` (live process compromise in scope; auth-bound Keystore keys, passphrase KDF, persisted lockout, no sole PIN). Real Android Keystore TEE/StrongBox hardware execution remains `DEVICE` / `NOT VERIFIED`.

**Storage permission boundary (`SEC-K`, PR #110):** SAF v1 provides folder browsing only; it does not provide search indexing by URI. The existing search indexer is filesystem-path based and is gated on All-Files Access. When that permission is revoked, the app clears visible results and blocks new searches, but previously persisted encrypted index metadata remains in the app-private database until explicit index deletion or full Vault wipe. Do not describe this as index erasure.

---

## Component-by-Component STRIDE Analysis

### 1. Encrypted Vault & Key Management (`core-security`, `feature-vault`)

| Threat Category | Specific Threat | Planned Mitigation & Verification Control |
|---|---|---|
| **Spoofing** | Unauthorized person with unlocked phone accesses vault using weak 4–6 digit PIN brute force. | Reject sole 4–6 digit PIN as cryptographic gate; require BiometricPrompt/DeviceCredential or strong passphrase + KDF (PBKDF2 600k–1.2M bounded; Argon2id evaluation deferred per `SEC-B`) with persisted exponential lockout. **Residual (`SEC-A`):** file-based lockout counter (`FileLockoutStateStore`) resets if app data is cleared. |
| **Tampering** | Attacker modifies encrypted vault blobs or DB pages on disk to corrupt or alter content. | Authenticated encryption (AEAD AES-256-GCM for file blobs; SQLCipher HMAC page verification for DB). Tampered ciphertext must fail decryption with zero partial output (`decryptStream` contract documented under `SEC-M`). |
| **Repudiation** | Ambiguous audit state after failed unlock attempts or vault lock events. | Local-only structured security event counters (failed attempts, lockout timestamps) without PII; no unverified security claims in UI. |
| **Information Disclosure** | Vault DB or files leaked via Android Auto Backup, Recents thumbnail, Logcat, or plaintext fallback DB. | `android:allowBackup="false"` + strict exclude rules (verified statically and via `aapt2` in CI; OS-level enforcement remains `DEVICE`); `FLAG_SECURE` on vault screens (`DEVICE`); zero legacy plaintext DB fallback; never log file names, paths, keys, or tokens. |
| **Denial of Service** | Lockout loop or Keystore key invalidation permanently bricks app without clear recovery UX. | Handle `KeyPermanentlyInvalidatedException` explicitly with honest user-facing recovery/restore guidance; bounded lockout timing per `OD-05`. |
| **Elevation of Privilege** | Bypassing vault lock state via deep link, activity recreation, or direct component export. | Single exported launcher activity only (`MainActivity`, plus `ProfileInstallReceiver` guarded by `android.permission.DUMP` verified via `aapt2` on release APK); all secondary routes check vault lock state inside repository/domain layer, not only UI navigation. |

**Full Vault wipe (`SEC-L`, PR #111):** the unlocked-Vault UI requires explicit confirmation. The coordinator writes and fsyncs a durable intent before deletion, serializes against restore operations, quiesces backup staging/flush before taking the exclusive session gate, blocks new unlock/setup, removes the encrypted database and SQLite sidecars, blobs, local staging, restore journal/rollback and security temp files, invalidates the Android Keystore KEK, and verifies paths before clearing/fsyncing the intent. Startup replays a pending wipe before restore recovery. A partial failure retains the intent and keeps the Vault fail-closed. Exported backups outside app-private storage remain untouched. This is application-level deletion/key invalidation, not forensic flash sanitization; physical power-loss and hardware Keystore behavior remain `DEVICE`.

---

### 2. Local Backup (`core-backup`)

| Threat Category | Specific Threat | Planned Mitigation & Verification Control |
|---|---|---|
| **Spoofing** | Malicious app supplies a spoofed destination URI or swaps backup target. | User selects destination explicitly via SAF `CreateDocument`; write to temp stream/staging before finalizing. |
| **Tampering** | Torn snapshot (DB captured mid-write without WAL) produces silently corrupted backup. | Acquire exclusive write barrier, checkpoint WAL (`PRAGMA wal_checkpoint(TRUNCATE)`), bundle DB + manifest + cryptographic checksums/MAC inside encrypted backup format. |
| **Repudiation** | User believes backup succeeded when write was truncated or skipped. | Verify written byte count + manifest digest before reporting success; no false "Scheduled cloud backup is live" claims. |
| **Information Disclosure** | Plaintext metadata or unencrypted temp snapshot left in cache/shared storage; outer archive metadata exposure. | Encrypt backup payload with user-controlled/key-wrapped archive encryption; clean up staging files in `finally` blocks and on startup sweep. **Residual (`P-03`):** the outer ZIP container itself is not encrypted, so archive entry names and `manifest.txt` remain visible even though the DB snapshot, blobs, and key envelope payloads are individually encrypted. |
| **Denial of Service** | Low disk space during snapshot leaves orphaned gigabytes in app cache. | Pre-flight space check where available + bounded streaming copy + automatic stale staging cleanup. |
| **Elevation of Privilege** | Backup process accesses files outside app-private vault + user-selected SAF URI. | Strict path canonicalization, `onEnter` no-follow symlink checks (PR #80), and confine backup inputs to app-private vault directory + DB files. |

---

### 3. Staged Restore (`core-backup`)

| Threat Category | Specific Threat | Planned Mitigation & Verification Control |
|---|---|---|
| **Spoofing** | Crafted backup archive claims valid format/version from another app or incompatible schema. | Strict format header, version checks, and authenticated integrity verification prior to staging open. |
| **Tampering** | Zip-slip (`../`) path traversal inside backup archive overwrites arbitrary app files; corrupted SQLite DB replaces live DB. | Reject any entry resolving outside staging root; **mandatory restore pipeline**: extract to isolated staging dir → open with SQLCipher → `PRAGMA integrity_check` → `PRAGMA foreign_key_check` → atomic swap. |
| **Repudiation** | Partial restore leaves user unsure whether old or new data is active. | Atomic swap semantics with rollback on failure; crash-injection tests in Phase 4 prove live DB stays intact if crash occurs before commit marker. |
| **Information Disclosure** | Failed restore leaves decrypted staging artifacts on disk. | Delete staging directory on failure and on next app cold start. |
| **Denial of Service** | Archive bomb (decompression bomb) exhausts storage/RAM. | Enforce strict max uncompressed entry size, max file count, and streaming bounds. |
| **Elevation of Privilege** | Malicious backup injects SQL triggers/views or invalid foreign keys. | Run `integrity_check` + `foreign_key_check` + expected schema table validation before swapping. |

---

### 4. On-Device OCR (`core-ocr`)

| Threat Category | Specific Threat | Planned Mitigation & Verification Control |
|---|---|---|
| **Spoofing** | UI claims OCR is ready or 100% confident when engine failed or model is missing. | Explicit `OcrEngineReadiness` state (`Ready`, `Unavailable`, `MissingAssets`) and real engine-reported confidence or `null` when engine does not supply confidence (never hardcode `1.0`). |
| **Tampering** | Malformed/corrupt image or PDF crafted to crash decoder or overflow memory. | Downsample/decode with bounded dimensions (`BitmapFactory.Options.inSampleSize`), isolate per-job failure without crashing queue. |
| **Repudiation** | Cancelled OCR job silently overwrites DB or keeps running after user cancels. | Durable per-job queue with unique `jobId` cancellation tokens (no global boolean cancel flag); check cancellation before writing OCR results. |
| **Information Disclosure** | OCR sends vault documents to cloud servers without consent, or writes temp bitmaps to external cache. | Strictly on-device OCR only; decode in memory or app-private encrypted/ephemeral cache cleaned immediately; never transmit document bytes off-device. |
| **Denial of Service** | Large batch of multi-page PDFs blocks UI thread or causes OOM/ANR. | Background worker queue with bounded concurrency (1–2 jobs), per-page memory cap, and durable resume across process death. |
| **Elevation of Privilege** | OCR worker reads vault files while vault is locked. | OCR worker must respect vault lock policy (only runs while authorized or with explicit policy per `OD-05` / `OD-19`). |

---

### 5. Search Index (`core-search`, `feature-search`)

> No FTS entity or virtual table exists in Room schema v6; the FTS mitigations below are planned.

| Threat Category | Specific Threat | Planned Mitigation & Verification Control |
|---|---|---|
| **Spoofing** | Search claims "full-text OCR body search" while only matching filename/tags. | Planned: an FTS table will index normalized full OCR body text + title/metadata, and unit tests will verify body-only terms match accurately. |
| **Tampering** | Special FTS syntax characters (`*`, `"`, `NEAR`, `OR`, SQL metacharacters) cause query injection or crashes. | Planned: parameterized Room/SQLite queries plus a deterministic FTS query sanitizer & Unicode normalizer tested with fuzz/adversarial inputs. |
| **Repudiation** | Search results appear stale after file deletion or vault edit. | Planned: transactional updates/triggers will keep the FTS index synchronized with document mutations, and deleting a vault record will purge its FTS rows. |
| **Information Disclosure** | FTS index stored in separate plaintext DB or leaks snippets in logs/notifications. | Planned: the FTS virtual table will reside **inside** the SQLCipher-encrypted database; never log search queries or snippets. |
| **Denial of Service** | Broad query (`"a"`) materializes tens of thousands of rows in memory causing OOM. | Mandatory strict paging (`LIMIT`/`OFFSET` or Paging 3); unit test enforces page size cap and rejects unbounded queries. |
| **Elevation of Privilege** | Search returns vault entries while vault is locked. | Vault-scoped entries are unreachable when vault DB/session is locked. |

---

### 6. Google Drive Integration (`core-drive` — Not in v1)

> Status: Google Drive backup/sync is **excluded from v1** (`OD-09` / `OD-13`; scheduled cloud backup disabled per `OD-14`). `core-drive` is an unwired skeleton with zero network permissions in the packaged APK.

| Threat Category | Specific Threat | Planned Mitigation & Verification Control |
|---|---|---|
| **Spoofing** | Phishing/misleading UI implies full Drive browsing under `drive.file`, or treats local disconnect as server-side revocation. | Match UI capabilities strictly to approved OAuth scope (`OD-09`); separate "Disconnect locally" from "Revoke Google access" (calls Google OAuth revoke endpoint + clears local tokens). |
| **Tampering** | Partial/interrupted Drive download overwrites a valid local file. | Download to isolated `.part` staging file → verify checksum/size → atomic rename only on completion. |
| **Repudiation** | Failed resumable upload leaves user thinking cloud backup completed. | Track resumable session URI, verify final HTTP 200/201 + server file ID + MD5/size check before marking uploaded. |
| **Information Disclosure** | OAuth access/refresh tokens stored in plaintext SharedPreferences or logged by OkHttp interceptor; unencrypted vault files uploaded. | Store tokens encrypted via Keystore-backed storage; disable HTTP body/header token logging in release; only upload encrypted backup artifacts (never raw plaintext vault files unless user explicitly exports). |
| **Denial of Service** | Infinite retry loop on 401/403/429 drains battery and hits API quota. | Bounded exponential backoff with jitter; single refresh attempt on 401 before transitioning to `ReauthRequired` state. |
| **Elevation of Privilege** | Over-broad OAuth scope (`drive` full access) exposes unrelated user files. | Least-privilege scope (`drive.appdata` provisional default or `drive.file` per `OD-09`, pending written owner confirmation); no broad `drive` scope without explicit owner approval and Google verification plan. |

---

### 7. Storage & File Browser (`core-storage`, `feature-browser`)

| Threat Category | Specific Threat | Planned Mitigation & Verification Control |
|---|---|---|
| **Spoofing** | Misleading MIME type or extension tricks user into opening malicious payload. | Inspect content resolver MIME + filename safely; open external viewers via explicit `FileProvider` with minimal read-only URI grant (`FLAG_GRANT_READ_URI_PERMISSION`). |
| **Tampering** | Path traversal (`../`) or symlink attack during import/export/move. | Canonicalize paths and validate target remains within allowed root; stage writes before rename. |
| **Repudiation** | Destructive file deletion or duplicate cleanup removes wrong files silently. | Explicit user confirmation for deletes; never auto-select all-but-oldest in any duplicate cleaner; honest wording (no false "secure delete / zeroization" claims on flash/F2FS storage). |
| **Information Disclosure** | Broad storage permission (`MANAGE_EXTERNAL_STORAGE` / `READ_EXTERNAL_STORAGE`) over-exposes unrelated files or violates Play Policy. | Default to zero-permission SAF (`OpenDocument`, `OpenDocumentTree`) and Android Photo Picker (`PickVisualMedia`) per `OD-04`. |
| **Denial of Service** | Listing a directory with 50,000 files freezes main thread. | All storage I/O on `Dispatchers.IO` with cancellation support and incremental/paged rendering. |
| **Elevation of Privilege** | Exported `FileProvider` leaks internal vault paths. | Restrict `FileProvider` `<paths>` strictly to a dedicated temporary export subfolder, never the root `filesDir` or database directory. |
