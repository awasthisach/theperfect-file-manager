# Vault Blob Streaming Encryption & Decryption — Item A3

- **Status:** IMPLEMENTED in `core-security`; CI unit tests cover the format and failure cases.
- **Scope:** `VaultBlobCipher.kt`, its streaming tests, and the current Vault note/preview adapters.
- **Compatibility:** Reads legacy format `0x01` and current format `0x02`; all new encryption writes `0x02`. Existing `0x01` files are not migrated automatically.

## 1. Current implementation

### 1.1 Format `0x01` — legacy reader

- Header: ASCII magic `TPVB` (4 bytes), version `0x01` (1 byte), random GCM IV (12 bytes).
- AES-256-GCM authenticates the header and `blobId` as associated data; the authentication tag is 16 bytes.
- The reader feeds ciphertext through `Cipher.update(...)` and calls `doFinal()` to verify the final tag.
- **Memory limitation:** JCA providers may buffer GCM decryption data until tag verification. The v1 reader removes the old full-file `readBytes()` and duplicate array copies, but bounded total memory for very large v1 files is **not guaranteed**.

### 1.2 Format `0x02` — chunked streaming format

- Header is 25 bytes: `TPVB` (4), version `0x02` (1), big-endian chunk plaintext size (4), fresh random stream salt (16).
- Default chunk plaintext size is 65,536 bytes (64 KiB); accepted sizes are bounded from 4 KiB through 1 MiB.
- A per-blob stream key is derived with HKDF-SHA256 from the blob key, stream salt, and blob ID.
- Each chunk uses AES-256-GCM with a 16-byte tag. Its nonce binds the monotonically increasing chunk index and final-chunk flag; AAD binds the complete header, blob ID, index, and final flag.
- Empty input is represented by one authenticated final chunk. The framing detects truncation, trailing bytes, chunk reordering/duplication, tampering, and blob-ID substitution.
- Working buffers are bounded by the configured chunk size rather than the total file size. This describes application-managed buffers; it is not a measured Android native-RSS guarantee.

### 1.3 Public APIs and file safety

| API | Behavior |
|---|---|
| `encryptStream` | Writes format `0x02` from an input stream. |
| `decryptStream` | Dispatches by version and reads `0x01` or `0x02`. |
| `encryptFile` | Streams to a sibling `.stage.tmp`, flushes and syncs it, then atomically commits. |
| `decryptFileVerified` | Streams to a sibling staging file; commits only after complete authentication and EOF. On failure, deletes staging and leaves an absent or pre-existing destination unchanged. |
| `encryptBytes` / `decryptBytes` | Convenience wrappers around stream APIs. Their byte-array inputs/outputs necessarily remain in memory. |

The file APIs stage output before replacing the destination. The stream APIs themselves write to the caller-supplied output stream; callers that require all-or-nothing destination semantics must use the file API or provide their own staging layer.

## 2. Current production integration — important boundary

The streaming file APIs exist and are covered by tests, but the current note/preview UI path is not end-to-end file streaming:

- `VaultBlobWriter.writeEncryptedNote` accepts `plaintextBytes: ByteArray`, calls `encryptBytes`, and writes the encrypted bytes atomically. This is the current note-writing adapter, not a large-file import pipeline.
- `VaultItemPreviewReader` rejects encrypted blobs larger than `MAX_PREVIEW_BLOB_BYTES = 2 MiB`. For accepted small previews it uses `readBytes()` and `decryptBytes`, then wipes the decrypted byte array after creating the preview text.
- Therefore the preview path has a 2 MiB encrypted-blob guard, but it is intentionally in-memory for small text previews. Do not describe all Vault UI operations as streaming large files.

## 3. Verification evidence

The current `VaultBlobCipherStreamingTest` covers:

- Empty, small, exact-chunk, and multi-chunk boundary round trips.
- Fresh per-encryption stream salt and cross-API compatibility.
- A generated **12 MiB** file encrypted/decrypted through file streaming, verified by streaming SHA-256, plus a middle-of-file tamper case that must leave no destination or staging file.
- Legacy `0x01` golden-vector and file compatibility without modifying/migrating the original blob.
- Header, chunk, tag, blob-ID, truncation, trailing-data, reordering, and duplication rejection, including preservation of an existing destination.
- A static check that `VaultBlobCipher.kt` does not call full-file `readBytes()`.

The 12 MiB test proves functional streaming and integrity behavior for that test size. It is **not** a 50 MiB heap benchmark, a native-RSS measurement, or proof of Android device memory behavior.

## 4. Compatibility and operational risks

- New `0x02` blobs cannot be read by older app builds that only understand `0x01`. Backups containing v2 blobs require a compatible app version for restore.
- Existing v1 blobs remain readable and are left untouched; there is no automatic bulk migration.
- The master DEK, key envelopes, file-blob key derivation entry point, and Room/SQLCipher schema are unchanged by the blob format.
- Keep backup/restore readers compatible with both formats before changing or removing v1 support.

## 5. Verification not performed

- Android ART/Conscrypt native memory behavior on physical devices: **NOT VERIFIED**.
- Large-file performance and peak RSS on physical devices: **NOT VERIFIED**.
- 50 MiB or larger heap/RSS benchmark: **NOT RUN**.
- Device-specific storage behavior and crash/power-loss testing of file staging: **NOT VERIFIED**.

JVM tests establish the listed format, compatibility, integrity, and staging behaviors only. They do not certify hardware-backed security or real-device performance.
