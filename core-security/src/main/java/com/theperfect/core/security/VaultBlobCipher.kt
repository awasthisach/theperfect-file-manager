package com.theperfect.core.security

import com.theperfect.core.model.security.VaultTamperException
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * RFC 5869 HKDF-SHA256 subkey deriver producing cryptographically independent 32-byte subkeys
 * for SQLCipher database encryption and vault file-blob AEAD encryption.
 */
object VaultSubkeyDeriver {
  private const val HMAC_SHA256 = "HmacSHA256"
  private val HKDF_SALT = "the-perfect-vault-hkdf-salt-v1".toByteArray(Charsets.UTF_8)
  private val INFO_DATABASE_KEY = "the-perfect:vault:sqlcipher-db:v1".toByteArray(Charsets.UTF_8)
  private val INFO_FILE_BLOB_KEY = "the-perfect:vault:file-blobs:v1".toByteArray(Charsets.UTF_8)

  fun deriveDatabaseKey(masterDek: ByteArray): ByteArray =
    hkdfSha256(masterDek, INFO_DATABASE_KEY, VaultCryptoConstants.MASTER_DEK_BYTES)

  fun deriveFileBlobKey(masterDek: ByteArray): ByteArray =
    hkdfSha256(masterDek, INFO_FILE_BLOB_KEY, VaultCryptoConstants.MASTER_DEK_BYTES)

  private fun hkdfSha256(
    ikm: ByteArray,
    info: ByteArray,
    outputLength: Int,
  ): ByteArray {
    require(ikm.size == VaultCryptoConstants.MASTER_DEK_BYTES) {
      "Master DEK must be ${VaultCryptoConstants.MASTER_DEK_BYTES} bytes."
    }
    require(outputLength in 1..32) { "HKDF single-block outputLength must be 1..32." }

    val extractMac = Mac.getInstance(HMAC_SHA256)
    extractMac.init(SecretKeySpec(HKDF_SALT, HMAC_SHA256))
    val prk = extractMac.doFinal(ikm)
    return try {
      val expandMac = Mac.getInstance(HMAC_SHA256)
      expandMac.init(SecretKeySpec(prk, HMAC_SHA256))
      expandMac.update(info)
      expandMac.update(1.toByte())
      val okm = expandMac.doFinal()
      try {
        okm.copyOf(outputLength)
      } finally {
        Arrays.fill(okm, 0.toByte())
      }
    } finally {
      Arrays.fill(prk, 0.toByte())
    }
  }
}

/**
 * Authenticated AES-256-GCM vault blob cipher (THREAT_MODEL.md Tampering mitigation):
 * - Always writes format `0x02`: 25-byte header (`"TPVB"` + `0x02` + 4B big-endian
 *   `chunkPlaintextSize` + 16B `streamSalt`) followed by chunked AES-256-GCM records, each
 *   authenticated with its own deterministic 12-byte nonce (`chunkIndex || finalFlag || 0x000000`)
 *   and 16-byte GCM tag under a per-blob HKDF-SHA256 stream key.
 * - Reads both legacy format `0x01` (single-shot AES-256-GCM) and format `0x02` transparently
 *   via streaming I/O without loading full files into memory. Legacy `0x01` blobs are never
 *   automatically migrated.
 * - On decryption failure, truncation, or tampering: throws [VaultTamperException] and
 *   produces ZERO partial output at `destinationFile`.
 */
class VaultBlobCipher(
  private val secureRandom: SecureRandom = SecureRandom(),
) {
  fun encryptBytes(
    blobKey: ByteArray,
    blobId: String,
    plaintext: ByteArray,
  ): ByteArray {
    val estimatedOverhead = HEADER_V2_BYTES + VaultCryptoConstants.GCM_TAG_BYTES
    val output = ByteArrayOutputStream(plaintext.size + estimatedOverhead)
    encryptStream(
      blobKey = blobKey,
      blobId = blobId,
      input = ByteArrayInputStream(plaintext),
      output = output,
    )
    return output.toByteArray()
  }

  fun decryptBytes(
    blobKey: ByteArray,
    blobId: String,
    encryptedPayload: ByteArray,
  ): ByteArray {
    val output = ByteArrayOutputStream()
    decryptStream(
      blobKey = blobKey,
      blobId = blobId,
      input = ByteArrayInputStream(encryptedPayload),
      output = output,
    )
    return output.toByteArray()
  }

  /**
   * Streams plaintext from [input] and writes an authenticated format `0x02` chunked AES-256-GCM
   * blob to [output]. Callers remain responsible for closing [input] and [output].
   */
  fun encryptStream(
    blobKey: ByteArray,
    blobId: String,
    input: InputStream,
    output: OutputStream,
    chunkPlaintextSize: Int = DEFAULT_CHUNK_PLAINTEXT_BYTES,
  ) {
    validateKeyAndBlobId(blobKey, blobId)
    require(chunkPlaintextSize in MIN_CHUNK_PLAINTEXT_BYTES..MAX_CHUNK_PLAINTEXT_BYTES) {
      "chunkPlaintextSize must be in $MIN_CHUNK_PLAINTEXT_BYTES..$MAX_CHUNK_PLAINTEXT_BYTES."
    }

    val streamSalt = ByteArray(STREAM_SALT_BYTES).also { secureRandom.nextBytes(it) }
    val header = buildV2Header(chunkPlaintextSize, streamSalt)
    val streamKey = deriveV2StreamKey(blobKey, streamSalt, blobId)
    val aadPrefix = buildV2AadPrefix(header, blobId)
    val aadBuf = ByteArray(aadPrefix.size + CHUNK_AAD_SUFFIX_BYTES).also {
      aadPrefix.copyInto(it, destinationOffset = 0)
    }
    val nonce = ByteArray(VaultCryptoConstants.GCM_IV_BYTES)
    val plainBuf = ByteArray(chunkPlaintextSize)
    val cipherBuf = ByteArray(chunkPlaintextSize + VaultCryptoConstants.GCM_TAG_BYTES)

    try {
      val secretKeySpec = SecretKeySpec(streamKey, "AES")
      val cipher = Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION)
      output.write(header)

      var carryByte = input.read()
      if (carryByte == -1) {
        encryptAndWriteV2Chunk(
          cipher = cipher,
          secretKeySpec = secretKeySpec,
          nonce = nonce,
          aadBuf = aadBuf,
          aadPrefixLength = aadPrefix.size,
          chunkIndex = 0L,
          isFinal = true,
          plainBuf = plainBuf,
          plainLen = 0,
          cipherBuf = cipherBuf,
          output = output,
        )
        output.flush()
        return
      }

      var chunkIndex = 0L
      while (true) {
        if (chunkIndex < 0L) {
          throw VaultTamperException("Vault blob chunk index overflow.")
        }
        plainBuf[0] = carryByte.toByte()
        val filled = 1 + readUpTo(input, plainBuf, offset = 1, maxLen = chunkPlaintextSize - 1)
        val nextCarry = if (filled < chunkPlaintextSize) -1 else input.read()
        val isFinal = nextCarry == -1

        encryptAndWriteV2Chunk(
          cipher = cipher,
          secretKeySpec = secretKeySpec,
          nonce = nonce,
          aadBuf = aadBuf,
          aadPrefixLength = aadPrefix.size,
          chunkIndex = chunkIndex,
          isFinal = isFinal,
          plainBuf = plainBuf,
          plainLen = filled,
          cipherBuf = cipherBuf,
          output = output,
        )

        if (isFinal) {
          break
        }
        carryByte = nextCarry
        chunkIndex += 1L
      }
      output.flush()
    } finally {
      Arrays.fill(streamKey, 0.toByte())
      Arrays.fill(plainBuf, 0.toByte())
      Arrays.fill(cipherBuf, 0.toByte())
      Arrays.fill(aadBuf, 0.toByte())
      Arrays.fill(nonce, 0.toByte())
    }
  }

  /**
   * Authenticates and streams plaintext from an encrypted vault blob in [input] to [output].
   * Transparently reads both legacy format `0x01` and streaming format `0x02`.
   * Callers remain responsible for closing [input] and [output].
   *
   * **Partial-output contract (SEC-M):** This method is **not** all-or-nothing on [output].
   * - Legacy `0x01` calls `Cipher.update()` while reading and may write unauthenticated plaintext
   *   bytes before `doFinal()` verifies the GCM tag.
   * - Chunked `0x02` authenticates each chunk before writing it, but earlier authenticated chunks
   *   remain in [output] if a later chunk fails verification or is truncated.
   * Callers MUST write to an unexposed/temporary sink (or discard/digest stream) and discard it
   * if [VaultTamperException] or any I/O exception is thrown. Prefer [decryptFileVerified] for
   * atomic file output.
   */
  fun decryptStream(
    blobKey: ByteArray,
    blobId: String,
    input: InputStream,
    output: OutputStream,
  ) {
    validateKeyAndBlobId(blobKey, blobId)

    val prefix = ByteArray(HEADER_PREFIX_BYTES)
    val prefixRead = readUpTo(input, prefix, offset = 0, maxLen = HEADER_PREFIX_BYTES)
    if (prefixRead < HEADER_PREFIX_BYTES) {
      throw VaultTamperException("Encrypted vault blob is truncated.")
    }
    for (i in MAGIC.indices) {
      if (prefix[i] != MAGIC[i]) {
        throw VaultTamperException("Invalid vault blob magic header.")
      }
    }

    when (prefix[4]) {
      FORMAT_VERSION_V1 -> decryptV1Stream(blobKey, blobId, prefix, input, output)
      FORMAT_VERSION_V2 -> decryptV2Stream(blobKey, blobId, prefix, input, output)
      else -> throw VaultTamperException("Unsupported vault blob format version.")
    }
  }

  /**
   * Encrypts [sourceFile] to [destinationFile] in format `0x02` using bounded-memory streaming
   * I/O, staging to a sibling temp file before atomic commit.
   */
  fun encryptFile(
    blobKey: ByteArray,
    blobId: String,
    sourceFile: File,
    destinationFile: File,
    chunkPlaintextSize: Int = DEFAULT_CHUNK_PLAINTEXT_BYTES,
  ) {
    val parent = destinationFile.parentFile ?: error("Destination file must have a parent directory.")
    parent.mkdirs()
    val tmp = File(parent, ".${destinationFile.name}.stage.tmp")
    try {
      BufferedInputStream(FileInputStream(sourceFile), STREAM_IO_BUFFER_BYTES).use { input ->
        FileOutputStream(tmp).use { fos ->
          BufferedOutputStream(fos, STREAM_IO_BUFFER_BYTES).use { output ->
            encryptStream(
              blobKey = blobKey,
              blobId = blobId,
              input = input,
              output = output,
              chunkPlaintextSize = chunkPlaintextSize,
            )
            output.flush()
            fos.fd.sync()
          }
        }
      }
      moveFileAtomicallyWithFallback(tmp, destinationFile)
    } catch (e: Exception) {
      tmp.delete()
      throw e
    }
  }

  /**
   * Decrypts an encrypted blob file (format `0x01` or `0x02`) to [destinationFile] atomically
   * via bounded-memory streaming I/O. Plaintext is committed to [destinationFile] ONLY after
   * full AEAD verification and EOF succeed. On any tamper, truncation, or I/O error, the staged
   * temp file is deleted and [destinationFile] is NOT created or modified.
   */
  fun decryptFileVerified(
    blobKey: ByteArray,
    blobId: String,
    encryptedFile: File,
    destinationFile: File,
  ) {
    val parent = destinationFile.parentFile ?: error("Destination file must have a parent directory.")
    parent.mkdirs()
    val tmp = File(parent, ".${destinationFile.name}.stage.tmp")
    try {
      BufferedInputStream(FileInputStream(encryptedFile), STREAM_IO_BUFFER_BYTES).use { input ->
        FileOutputStream(tmp).use { fos ->
          BufferedOutputStream(fos, STREAM_IO_BUFFER_BYTES).use { output ->
            decryptStream(
              blobKey = blobKey,
              blobId = blobId,
              input = input,
              output = output,
            )
            output.flush()
            fos.fd.sync()
          }
        }
      }
      moveFileAtomicallyWithFallback(tmp, destinationFile)
    } catch (e: Exception) {
      tmp.delete()
      throw e
    }
  }

  private fun decryptV1Stream(
    blobKey: ByteArray,
    blobId: String,
    prefix: ByteArray,
    input: InputStream,
    output: OutputStream,
  ) {
    val header = ByteArray(HEADER_V1_BYTES)
    prefix.copyInto(header, destinationOffset = 0)
    val ivRead = readUpTo(
      input = input,
      buffer = header,
      offset = HEADER_PREFIX_BYTES,
      maxLen = VaultCryptoConstants.GCM_IV_BYTES,
    )
    if (ivRead < VaultCryptoConstants.GCM_IV_BYTES) {
      throw VaultTamperException("Encrypted vault blob is truncated.")
    }

    val iv = header.copyOfRange(HEADER_PREFIX_BYTES, HEADER_V1_BYTES)
    val cipher = Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION)
    cipher.init(
      Cipher.DECRYPT_MODE,
      SecretKeySpec(blobKey, "AES"),
      GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv),
    )
    cipher.updateAAD(buildV1Aad(header, blobId))

    val readBuf = ByteArray(DEFAULT_CHUNK_PLAINTEXT_BYTES)
    var totalCiphertextBytes = 0L
    try {
      while (true) {
        val read = input.read(readBuf)
        if (read == -1) {
          break
        }
        if (read > 0) {
          totalCiphertextBytes += read.toLong()
          val partial = cipher.update(readBuf, 0, read)
          if (partial != null && partial.isNotEmpty()) {
            try {
              output.write(partial)
            } finally {
              Arrays.fill(partial, 0.toByte())
            }
          }
        }
      }

      if (totalCiphertextBytes < VaultCryptoConstants.GCM_TAG_BYTES.toLong()) {
        throw VaultTamperException("Encrypted vault blob is truncated.")
      }

      val finalPlaintext = try {
        cipher.doFinal()
      } catch (badTag: AEADBadTagException) {
        throw VaultTamperException("Vault blob failed AEAD integrity verification.", badTag)
      }
      try {
        if (finalPlaintext.isNotEmpty()) {
          output.write(finalPlaintext)
        }
      } finally {
        Arrays.fill(finalPlaintext, 0.toByte())
      }
      output.flush()
    } finally {
      Arrays.fill(readBuf, 0.toByte())
      Arrays.fill(iv, 0.toByte())
    }
  }

  private fun decryptV2Stream(
    blobKey: ByteArray,
    blobId: String,
    prefix: ByteArray,
    input: InputStream,
    output: OutputStream,
  ) {
    val header = ByteArray(HEADER_V2_BYTES)
    prefix.copyInto(header, destinationOffset = 0)
    val restLen = HEADER_V2_BYTES - HEADER_PREFIX_BYTES
    val restRead = readUpTo(input, header, offset = HEADER_PREFIX_BYTES, maxLen = restLen)
    if (restRead < restLen) {
      throw VaultTamperException("Encrypted vault blob is truncated.")
    }

    val rawChunkSize = readUnsignedInt32BigEndian(header, offset = HEADER_PREFIX_BYTES)
    if (rawChunkSize !in MIN_CHUNK_PLAINTEXT_BYTES.toLong()..MAX_CHUNK_PLAINTEXT_BYTES.toLong()) {
      throw VaultTamperException("Invalid vault blob chunk size.")
    }
    val chunkPlaintextSize = rawChunkSize.toInt()
    val maxChunkWireSize = chunkPlaintextSize + VaultCryptoConstants.GCM_TAG_BYTES
    val streamSalt = header.copyOfRange(HEADER_V2_SALT_OFFSET, HEADER_V2_BYTES)

    val streamKey = deriveV2StreamKey(blobKey, streamSalt, blobId)
    val aadPrefix = buildV2AadPrefix(header, blobId)
    val aadBuf = ByteArray(aadPrefix.size + CHUNK_AAD_SUFFIX_BYTES).also {
      aadPrefix.copyInto(it, destinationOffset = 0)
    }
    val nonce = ByteArray(VaultCryptoConstants.GCM_IV_BYTES)
    val cipherBuf = ByteArray(maxChunkWireSize)
    val plainBuf = ByteArray(chunkPlaintextSize)

    try {
      val secretKeySpec = SecretKeySpec(streamKey, "AES")
      val cipher = Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION)

      var carryByte = input.read()
      if (carryByte == -1) {
        throw VaultTamperException("Encrypted vault blob is truncated.")
      }

      var chunkIndex = 0L
      while (true) {
        if (chunkIndex < 0L) {
          throw VaultTamperException("Vault blob chunk index overflow.")
        }
        cipherBuf[0] = carryByte.toByte()
        val filled = 1 + readUpTo(input, cipherBuf, offset = 1, maxLen = maxChunkWireSize - 1)
        val nextCarry = if (filled < maxChunkWireSize) -1 else input.read()
        val isFinal = nextCarry == -1

        if (filled < VaultCryptoConstants.GCM_TAG_BYTES) {
          throw VaultTamperException("Encrypted vault blob is truncated.")
        }

        val finalFlag = if (isFinal) FINAL_FLAG_TRUE else FINAL_FLAG_FALSE
        fillChunkNonce(nonce, chunkIndex, finalFlag)
        fillChunkAadSuffix(aadBuf, aadPrefix.size, chunkIndex, finalFlag)

        cipher.init(
          Cipher.DECRYPT_MODE,
          secretKeySpec,
          GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, nonce),
        )
        cipher.updateAAD(aadBuf)

        val plainLen = try {
          cipher.doFinal(cipherBuf, 0, filled, plainBuf, 0)
        } catch (badTag: AEADBadTagException) {
          throw VaultTamperException("Vault blob failed AEAD integrity verification.", badTag)
        }

        if (plainLen > 0) {
          output.write(plainBuf, 0, plainLen)
        }

        if (isFinal) {
          break
        }
        carryByte = nextCarry
        chunkIndex += 1L
      }
      output.flush()
    } finally {
      Arrays.fill(streamKey, 0.toByte())
      Arrays.fill(cipherBuf, 0.toByte())
      Arrays.fill(plainBuf, 0.toByte())
      Arrays.fill(aadBuf, 0.toByte())
      Arrays.fill(nonce, 0.toByte())
      Arrays.fill(streamSalt, 0.toByte())
    }
  }

  private fun encryptAndWriteV2Chunk(
    cipher: Cipher,
    secretKeySpec: SecretKeySpec,
    nonce: ByteArray,
    aadBuf: ByteArray,
    aadPrefixLength: Int,
    chunkIndex: Long,
    isFinal: Boolean,
    plainBuf: ByteArray,
    plainLen: Int,
    cipherBuf: ByteArray,
    output: OutputStream,
  ) {
    val finalFlag = if (isFinal) FINAL_FLAG_TRUE else FINAL_FLAG_FALSE
    fillChunkNonce(nonce, chunkIndex, finalFlag)
    fillChunkAadSuffix(aadBuf, aadPrefixLength, chunkIndex, finalFlag)

    cipher.init(
      Cipher.ENCRYPT_MODE,
      secretKeySpec,
      GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, nonce),
    )
    cipher.updateAAD(aadBuf)
    val cipherLen = cipher.doFinal(plainBuf, 0, plainLen, cipherBuf, 0)
    output.write(cipherBuf, 0, cipherLen)
  }

  private fun validateKeyAndBlobId(blobKey: ByteArray, blobId: String) {
    require(blobKey.size == VaultCryptoConstants.MASTER_DEK_BYTES) { "Blob key must be 32 bytes." }
    require(blobId.isNotBlank()) { "blobId must not be blank." }
  }

  private fun buildV1Aad(header: ByteArray, blobId: String): ByteArray {
    val idBytes = blobId.toByteArray(Charsets.UTF_8)
    return ByteArray(header.size + 1 + idBytes.size).apply {
      header.copyInto(this, destinationOffset = 0)
      this[header.size] = '|'.code.toByte()
      idBytes.copyInto(this, destinationOffset = header.size + 1)
    }
  }

  private fun buildV2Header(chunkPlaintextSize: Int, streamSalt: ByteArray): ByteArray =
    ByteArray(HEADER_V2_BYTES).apply {
      MAGIC.copyInto(this, destinationOffset = 0)
      this[4] = FORMAT_VERSION_V2
      writeInt32BigEndian(this, offset = HEADER_PREFIX_BYTES, value = chunkPlaintextSize)
      streamSalt.copyInto(this, destinationOffset = HEADER_V2_SALT_OFFSET)
    }

  private fun buildV2AadPrefix(headerV2: ByteArray, blobId: String): ByteArray {
    val idBytes = blobId.toByteArray(Charsets.UTF_8)
    return ByteArray(headerV2.size + 1 + idBytes.size + 1).apply {
      headerV2.copyInto(this, destinationOffset = 0)
      this[headerV2.size] = '|'.code.toByte()
      idBytes.copyInto(this, destinationOffset = headerV2.size + 1)
      this[headerV2.size + 1 + idBytes.size] = '|'.code.toByte()
    }
  }

  private fun deriveV2StreamKey(
    blobKey: ByteArray,
    streamSalt: ByteArray,
    blobId: String,
  ): ByteArray {
    val idBytes = blobId.toByteArray(Charsets.UTF_8)
    val info = ByteArray(INFO_V2_STREAM_PREFIX.size + idBytes.size).apply {
      INFO_V2_STREAM_PREFIX.copyInto(this, destinationOffset = 0)
      idBytes.copyInto(this, destinationOffset = INFO_V2_STREAM_PREFIX.size)
    }

    val extractMac = Mac.getInstance(HMAC_SHA256)
    extractMac.init(SecretKeySpec(streamSalt, HMAC_SHA256))
    val prk = extractMac.doFinal(blobKey)
    return try {
      val expandMac = Mac.getInstance(HMAC_SHA256)
      expandMac.init(SecretKeySpec(prk, HMAC_SHA256))
      expandMac.update(info)
      expandMac.update(1.toByte())
      val okm = expandMac.doFinal()
      try {
        okm.copyOf(VaultCryptoConstants.MASTER_DEK_BYTES)
      } finally {
        Arrays.fill(okm, 0.toByte())
      }
    } finally {
      Arrays.fill(prk, 0.toByte())
    }
  }

  private fun fillChunkNonce(nonce: ByteArray, chunkIndex: Long, finalFlag: Byte) {
    writeInt64BigEndian(nonce, offset = 0, value = chunkIndex)
    nonce[8] = finalFlag
    nonce[9] = 0
    nonce[10] = 0
    nonce[11] = 0
  }

  private fun fillChunkAadSuffix(
    aadBuf: ByteArray,
    offset: Int,
    chunkIndex: Long,
    finalFlag: Byte,
  ) {
    writeInt64BigEndian(aadBuf, offset = offset, value = chunkIndex)
    aadBuf[offset + 8] = finalFlag
  }

  private fun readUpTo(
    input: InputStream,
    buffer: ByteArray,
    offset: Int,
    maxLen: Int,
  ): Int {
    var total = 0
    while (total < maxLen) {
      val read = input.read(buffer, offset + total, maxLen - total)
      if (read == -1) {
        break
      }
      total += read
    }
    return total
  }

  private fun writeInt32BigEndian(dest: ByteArray, offset: Int, value: Int) {
    dest[offset] = ((value ushr 24) and 0xFF).toByte()
    dest[offset + 1] = ((value ushr 16) and 0xFF).toByte()
    dest[offset + 2] = ((value ushr 8) and 0xFF).toByte()
    dest[offset + 3] = (value and 0xFF).toByte()
  }

  private fun readUnsignedInt32BigEndian(src: ByteArray, offset: Int): Long =
    ((src[offset].toLong() and 0xFFL) shl 24) or
      ((src[offset + 1].toLong() and 0xFFL) shl 16) or
      ((src[offset + 2].toLong() and 0xFFL) shl 8) or
      (src[offset + 3].toLong() and 0xFFL)

  private fun writeInt64BigEndian(dest: ByteArray, offset: Int, value: Long) {
    dest[offset] = ((value ushr 56) and 0xFFL).toByte()
    dest[offset + 1] = ((value ushr 48) and 0xFFL).toByte()
    dest[offset + 2] = ((value ushr 40) and 0xFFL).toByte()
    dest[offset + 3] = ((value ushr 32) and 0xFFL).toByte()
    dest[offset + 4] = ((value ushr 24) and 0xFFL).toByte()
    dest[offset + 5] = ((value ushr 16) and 0xFFL).toByte()
    dest[offset + 6] = ((value ushr 8) and 0xFFL).toByte()
    dest[offset + 7] = (value and 0xFFL).toByte()
  }

  companion object {
    private const val HMAC_SHA256 = "HmacSHA256"
    private val MAGIC: ByteArray = byteArrayOf('T'.code.toByte(), 'P'.code.toByte(), 'V'.code.toByte(), 'B'.code.toByte())
    internal const val FORMAT_VERSION_V1: Byte = 1
    internal const val FORMAT_VERSION_V2: Byte = 2
    private const val HEADER_PREFIX_BYTES: Int = 5
    internal const val HEADER_V1_BYTES: Int = 4 + 1 + VaultCryptoConstants.GCM_IV_BYTES
    private const val STREAM_SALT_BYTES: Int = 16
    private const val HEADER_V2_SALT_OFFSET: Int = HEADER_PREFIX_BYTES + 4
    internal const val HEADER_V2_BYTES: Int = HEADER_V2_SALT_OFFSET + STREAM_SALT_BYTES
    private const val CHUNK_AAD_SUFFIX_BYTES: Int = 8 + 1
    private const val FINAL_FLAG_FALSE: Byte = 0
    private const val FINAL_FLAG_TRUE: Byte = 1
    private val INFO_V2_STREAM_PREFIX: ByteArray =
      "the-perfect:vault:blob-v2:stream|".toByteArray(Charsets.UTF_8)

    const val MIN_CHUNK_PLAINTEXT_BYTES: Int = 4_096
    const val DEFAULT_CHUNK_PLAINTEXT_BYTES: Int = 65_536
    const val MAX_CHUNK_PLAINTEXT_BYTES: Int = 1_048_576
    private const val STREAM_IO_BUFFER_BYTES: Int = 65_536
  }
}
