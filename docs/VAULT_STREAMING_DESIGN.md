# Vault Blob Streaming Encryption & Decryption Design (Item A3)

- **Status:** Implemented in Item A3 (streaming format `0x02` write + dual-format `0x01`/`0x02` read; no migration of legacy `0x01` blobs)
- **Scope:** `core-security` (`VaultBlobCipher.kt`) and its unit tests
- **Branch / Base:** `main` (`origin/main` `409dc80`; one item, one commit; no new branch, no push)
- **Problem Statement:** `VaultBlobCipher.decryptFileVerified` previously read the entire encrypted blob into heap via `encryptedFile.readBytes()`, and `decryptBytes` allocated additional full-file copies (`copyOfRange`, `cipher.doFinal`). Large vault files could trigger `OutOfMemoryError` on Android. Item A3 removes `readBytes()` from `VaultBlobCipher` and introduces bounded-memory streaming encryption/decryption.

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
- **Symmetric streaming APIs (`VaultBlobCipher`):**
  - `encryptStream(blobKey, blobId, input, output, chunkPlaintextSize = DEFAULT_CHUNK_PLAINTEXT_BYTES)` — writes format `0x02` (25-byte header + chunked AES-256-GCM records, each with its own deterministic 12-byte nonce and trailing 16-byte authentication tag).
  - `decryptStream(blobKey, blobId, input, output)` — reads the 5-byte prefix (`"TPVB"` + version) and dispatches transparently to the legacy `0x01` streamed reader or the `0x02` chunked streaming reader.
  - `encryptFile(blobKey, blobId, sourceFile, destinationFile, chunkPlaintextSize = DEFAULT_CHUNK_PLAINTEXT_BYTES)` — streams via `BufferedInputStream`/`BufferedOutputStream` into `.${destinationFile.name}.stage.tmp`, flushes and fsyncs (`fd.sync()`), and commits atomically via `moveFileAtomicallyWithFallback(tmp, destinationFile)`.
  - `decryptFileVerified(blobKey, blobId, encryptedFile, destinationFile)` — removes `readBytes()` completely; streams through `decryptStream` into `.${destinationFile.name}.stage.tmp`, flushes and fsyncs, and commits atomically ONLY after EOF and final-chunk GCM verification succeed (deleting `tmp` on any failure so zero partial plaintext reaches `destinationFile`).
  - `encryptBytes(...)` / `decryptBytes(...)` — retained as thin wrappers delegating to `encryptStream` (always writes `0x02`) and `decryptStream` (reads both `0x01` and `0x02`) for existing small in-memory callers (`VaultUiViewModel`).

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

- `decryptFileVerified(...)`, `decryptStream(...)`, and `decryptBytes(...)` all share this version dispatch, so existing callers (including `VaultUiViewModel.openItemPreview`) transparently decrypt both `0x01` and `0x02` blobs.
- `encryptFile(...)`, `encryptStream(...)`, and `encryptBytes(...)` always emit format `0x02` (`assistant default`). Legacy `0x01` blobs remain untouched on disk and are never automatically migrated.
- Vault keys (`VaultKeyManager`), KEK wrapping, passphrase KDF/lockout flow, and `VaultSubkeyDeriver` remain completely unchanged.

---

## 3. Backward Compatibility (Zero Data Loss)

1. **Transparent dual-format reads:** Existing `0x01` blobs remain 100% readable indefinitely. Byte offset `4` (`0x01` vs `0x02`) unambiguously identifies the blob format without heuristics or metadata changes.
2. **No Room / SQLCipher schema change:** `VaultItemEntity` stores `id`, `storageRelativePath`, `sizeBytes` (plaintext size), and `contentSha256` (plaintext SHA-256). None of these depend on whether the encrypted blob file is `0x01` or `0x02`.
3. **No key or envelope change:** `VaultKeyManager`, `PassphraseKeyWrapper`, `key_envelopes.properties`, and `VaultSubkeyDeriver.deriveFileBlobKey(masterDek)` remain unchanged.
4. **Migration posture (locked `assistant default` for Item A3):**
   - **Dual-read `0x01` + `0x02`, always write `0x02`, NO automatic migration:** Existing `0x01` blobs remain untouched on disk and continue decrypting via the streamed `0x01` reader (eliminating `readBytes()` and redundant full-file array copies); all newly written blobs use format `0x02`. Zero risk of corrupting existing user blobs during an implicit migration.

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

### Adopted Decision (Item A3)

- **Resolved (`assistant default`, locked for Item A3):** Keep existing `0x01` blobs untouched on disk (no migration); read both `0x01` and `0x02`; always write `0x02`.

### `NOT VERIFIED` on Physical Device

- Real-world Android ART / native Conscrypt RSS memory behavior when encrypting and decrypting very large vault files on a physical Android device (`NOT VERIFIED on device`; JVM unit tests verify streaming correctness, chunk boundaries, legacy `0x01` compatibility, tamper/truncation rejection, and multi-megabyte round-trips only).
