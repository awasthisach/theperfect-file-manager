package com.theperfect.core.security

import com.theperfect.core.model.security.VaultTamperException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultBlobCipherStreamingTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private val fixedBlobKey: ByteArray = ByteArray(32) { idx -> (idx * 7 + 3).toByte() }

  @Test
  fun v2RoundTrip_coversEmptySmallExactAndMultiChunkBoundariesWithFreshSalt() {
    val cipher = VaultBlobCipher()
    val chunkSize = VaultBlobCipher.DEFAULT_CHUNK_PLAINTEXT_BYTES
    val boundarySizes = listOf(
      0,
      1,
      15,
      chunkSize - 1,
      chunkSize,
      chunkSize + 1,
      chunkSize * 2,
      chunkSize * 3 + 19,
    )

    val workDir = tempFolder.newFolder("v2_boundaries")
    for (size in boundarySizes) {
      val plaintext = deterministicBytes(size, seed = size + 17)
      val blobId = "blob-boundary-$size"

      // 1. In-memory bytes API writes format 0x02.
      val encA = cipher.encryptBytes(fixedBlobKey, blobId, plaintext)
      val encB = cipher.encryptBytes(fixedBlobKey, blobId, plaintext)
      assertEquals("TPVB", String(encA.copyOfRange(0, 4), Charsets.US_ASCII))
      assertEquals(VaultBlobCipher.FORMAT_VERSION_V2, encA[4])
      assertEquals(chunkSize, readInt32BigEndian(encA, offset = 5))
      assertFalse(
        "Repeated encryption must use fresh random streamSalt (size=$size)",
        encA.contentEquals(encB),
      )

      // Exact wire-length check proves no redundant trailing empty chunk on exact boundaries.
      val expectedChunks = if (size == 0) 1 else (size + chunkSize - 1) / chunkSize
      val expectedWireBytes =
        VaultBlobCipher.HEADER_V2_BYTES + size + expectedChunks * VaultCryptoConstants.GCM_TAG_BYTES
      assertEquals("Unexpected v2 wire length for size=$size", expectedWireBytes, encA.size)

      // 2. Round-trip via decryptBytes and fragmented decryptStream (13-byte reads).
      assertArrayEquals(plaintext, cipher.decryptBytes(fixedBlobKey, blobId, encA))
      val streamOut = ByteArrayOutputStream()
      cipher.decryptStream(
        blobKey = fixedBlobKey,
        blobId = blobId,
        input = FragmentedInputStream(ByteArrayInputStream(encB), maxStep = 13),
        output = streamOut,
      )
      assertArrayEquals(plaintext, streamOut.toByteArray())

      // 3. File streaming round-trip (encryptFile -> decryptFileVerified) + cross-API compatibility.
      val srcFile = File(workDir, "plain_$size.bin").apply { writeBytes(plaintext) }
      val encFile = File(workDir, "enc_$size.vblob")
      val decFile = File(workDir, "dec_$size.bin")
      cipher.encryptFile(fixedBlobKey, blobId, srcFile, encFile)
      cipher.decryptFileVerified(fixedBlobKey, blobId, encFile, decFile)
      assertTrue(decFile.isFile)
      assertArrayEquals(plaintext, decFile.readBytes())
      assertArrayEquals(plaintext, cipher.decryptBytes(fixedBlobKey, blobId, encFile.readBytes()))
      assertNoStagedTempFiles(workDir)
    }
  }

  @Test
  fun v2LargeFileStreaming_roundTripsMultiMegabyteFileAndRejectsMidStreamTamper() {
    val cipher = VaultBlobCipher()
    val blobId = "blob-large-12mib"
    val totalBytes = 12 * 1024 * 1024 // 192 full 64 KiB chunks
    val workDir = tempFolder.newFolder("v2_large")
    val srcFile = File(workDir, "source_12mib.bin")
    val encFile = File(workDir, "encrypted_12mib.vblob")
    val decFile = File(workDir, "decrypted_12mib.bin")

    // Generate deterministic 12 MiB file via bounded 64 KiB writes (no full-file allocation).
    val expectedSha256 = writeDeterministicLargeFileAndDigest(srcFile, totalBytes)

    cipher.encryptFile(fixedBlobKey, blobId, srcFile, encFile)
    val headerPrefix = ByteArray(5)
    FileInputStream(encFile).use { assertEquals(5, it.read(headerPrefix)) }
    assertEquals("TPVB", String(headerPrefix.copyOfRange(0, 4), Charsets.US_ASCII))
    assertEquals(VaultBlobCipher.FORMAT_VERSION_V2, headerPrefix[4])

    cipher.decryptFileVerified(fixedBlobKey, blobId, encFile, decFile)
    assertEquals(totalBytes.toLong(), decFile.length())
    assertEquals(expectedSha256, sha256FileStreaming(decFile))
    assertNoStagedTempFiles(workDir)

    // Flip 1 bit near the 6 MiB offset (middle chunk) and confirm full failure + zero output.
    val tamperedFile = File(workDir, "tampered_12mib.vblob")
    encFile.copyTo(tamperedFile, overwrite = true)
    java.io.RandomAccessFile(tamperedFile, "rw").use { raf ->
      val offset = 6L * 1024L * 1024L
      raf.seek(offset)
      val original = raf.readByte().toInt()
      raf.seek(offset)
      raf.writeByte(original xor 0x01)
    }

    val tamperedDest = File(workDir, "should_not_exist.bin")
    val error = assertThrowsVaultTamper {
      cipher.decryptFileVerified(fixedBlobKey, blobId, tamperedFile, tamperedDest)
    }
    assertNotNull(error)
    assertFalse("Mid-stream tamper must leave zero output file", tamperedDest.exists())
    assertNoStagedTempFiles(workDir)
  }

  @Test
  fun legacyV1Blob_stillDecryptsCleanlyWithoutMigratingOriginalFile() {
    val cipher = VaultBlobCipher()
    val workDir = tempFolder.newFolder("legacy_v1")

    // 1. Hardcoded golden v1 vector (fixedBlobKey, blobId="legacy-golden", fixed 12B IV, plaintext="legacy-v1-secret").
    val goldenPlaintext = "legacy-v1-secret".toByteArray(Charsets.UTF_8)
    val goldenIv = ByteArray(12) { idx -> (0xA0 + idx).toByte() }
    val goldenV1 = buildLegacyV1Payload(
      blobKey = fixedBlobKey,
      blobId = "legacy-golden",
      iv = goldenIv,
      plaintext = goldenPlaintext,
    )
    assertEquals(VaultBlobCipher.FORMAT_VERSION_V1, goldenV1[4])
    assertArrayEquals(goldenPlaintext, cipher.decryptBytes(fixedBlobKey, "legacy-golden", goldenV1))

    // 2. Empty, small, and multi-chunk (150 KiB) legacy v1 blobs via decryptBytes, decryptStream, decryptFileVerified.
    for (size in listOf(0, 42, 150 * 1024)) {
      val blobId = "legacy-v1-$size"
      val plaintext = deterministicBytes(size, seed = size + 91)
      val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
      val legacyPayload = buildLegacyV1Payload(fixedBlobKey, blobId, iv, plaintext)
      val legacyFile = File(workDir, "legacy_$size.vblob").apply { writeBytes(legacyPayload) }
      val destFile = File(workDir, "legacy_dec_$size.bin")

      cipher.decryptFileVerified(fixedBlobKey, blobId, legacyFile, destFile)
      assertArrayEquals(plaintext, destFile.readBytes())
      assertArrayEquals(
        "Legacy 0x01 file on disk must NOT be modified or migrated",
        legacyPayload,
        legacyFile.readBytes(),
      )
      assertEquals(VaultBlobCipher.FORMAT_VERSION_V1, legacyFile.readBytes()[4])
      assertNoStagedTempFiles(workDir)
    }

    // 3. Negative checks on legacy v1 blobs: tamper, blobId swap, truncation.
    val badTagV1 = goldenV1.copyOf().apply { this[size - 1] = (this[size - 1].toInt() xor 0x80).toByte() }
    val badFile = File(workDir, "legacy_bad.vblob").apply { writeBytes(badTagV1) }
    val badDest = File(workDir, "legacy_bad_out.bin")
    assertThrowsVaultTamper { cipher.decryptFileVerified(fixedBlobKey, "legacy-golden", badFile, badDest) }
    assertFalse(badDest.exists())

    assertThrowsVaultTamper { cipher.decryptBytes(fixedBlobKey, "wrong-blob-id", goldenV1) }
    assertThrowsVaultTamper { cipher.decryptBytes(fixedBlobKey, "legacy-golden", goldenV1.copyOf(32)) }
    assertNoStagedTempFiles(workDir)
  }

  @Test
  fun v2SingleChunkTamperHeaderTamperReorderDuplicateTrailingAndBlobSwap_allFailWithZeroPartialOutput() {
    val cipher = VaultBlobCipher()
    val chunkSize = VaultBlobCipher.MIN_CHUNK_PLAINTEXT_BYTES // 4096 B for crisp chunk offsets
    val chunkWireSize = chunkSize + VaultCryptoConstants.GCM_TAG_BYTES // 4112 B
    val blobId = "blob-tamper-matrix"
    val plaintext = deterministicBytes(chunkSize * 2 + 100, seed = 77) // 3 chunks: 0 (4096), 1 (4096), 2 (100)

    val out = ByteArrayOutputStream()
    cipher.encryptStream(
      blobKey = fixedBlobKey,
      blobId = blobId,
      input = ByteArrayInputStream(plaintext),
      output = out,
      chunkPlaintextSize = chunkSize,
    )
    val validV2 = out.toByteArray()
    val headerLen = VaultBlobCipher.HEADER_V2_BYTES
    val chunk0Start = headerLen
    val chunk1Start = headerLen + chunkWireSize
    val chunk2Start = headerLen + chunkWireSize * 2

    val cases = linkedMapOf<String, Pair<String, ByteArray>>(
      "flip_chunk0_ciphertext" to (blobId to flipByte(validV2, chunk0Start + 10)),
      "flip_chunk1_ciphertext" to (blobId to flipByte(validV2, chunk1Start + 10)),
      "flip_chunk2_tag" to (blobId to flipByte(validV2, validV2.size - 1)),
      "flip_header_salt" to (blobId to flipByte(validV2, 12)),
      "flip_header_chunk_size" to (blobId to flipByte(validV2, 7)),
      "invalid_magic" to (blobId to validV2.copyOf().apply { this[0] = 'X'.code.toByte() }),
      "unsupported_version_0x00" to (blobId to validV2.copyOf().apply { this[4] = 0x00 }),
      "unsupported_version_0x03" to (blobId to validV2.copyOf().apply { this[4] = 0x03 }),
      "chunk_size_zero" to (blobId to withChunkSize(validV2, 0)),
      "chunk_size_too_small" to (blobId to withChunkSize(validV2, 1024)),
      "chunk_size_too_large" to (blobId to withChunkSize(validV2, 2_000_000)),
      "chunk_size_uint32_max" to (blobId to withChunkSize(validV2, -1)),
      "swap_chunk0_and_chunk1" to (blobId to validV2.copyOf().apply {
        val c0 = validV2.copyOfRange(chunk0Start, chunk1Start)
        val c1 = validV2.copyOfRange(chunk1Start, chunk2Start)
        c1.copyInto(this, destinationOffset = chunk0Start)
        c0.copyInto(this, destinationOffset = chunk1Start)
      }),
      "duplicate_chunk0_into_chunk1" to (blobId to validV2.copyOf().apply {
        val c0 = validV2.copyOfRange(chunk0Start, chunk1Start)
        c0.copyInto(this, destinationOffset = chunk1Start)
      }),
      "trailing_extra_byte" to (blobId to validV2 + byteArrayOf(0x42)),
      "blob_id_swap" to ("different-blob-id" to validV2),
    )

    // Also test trailing extra chunk appended after an exact-boundary final chunk.
    val exactOut = ByteArrayOutputStream()
    cipher.encryptStream(
      blobKey = fixedBlobKey,
      blobId = blobId,
      input = ByteArrayInputStream(deterministicBytes(chunkSize, seed = 5)),
      output = exactOut,
      chunkPlaintextSize = chunkSize,
    )
    val exactV2 = exactOut.toByteArray()
    cases["trailing_chunk_after_exact_boundary"] = (blobId to (exactV2 + ByteArray(chunkWireSize) { 0x11 }))

    val workDir = tempFolder.newFolder("v2_tamper")
    val preExistingSentinel = "PREEXISTING_SENTINEL".toByteArray(Charsets.UTF_8)

    for ((name, spec) in cases) {
      val (decryptBlobId, corrupted) = spec
      val encFile = File(workDir, "$name.vblob").apply { writeBytes(corrupted) }
      val absentDest = File(workDir, "${name}_absent.bin")
      val existingDest = File(workDir, "${name}_existing.bin").apply { writeBytes(preExistingSentinel) }

      assertThrowsVaultTamper("Case '$name' must fail decryptFileVerified (absent dest)") {
        cipher.decryptFileVerified(fixedBlobKey, decryptBlobId, encFile, absentDest)
      }
      assertFalse("Case '$name' must not create destination file", absentDest.exists())

      assertThrowsVaultTamper("Case '$name' must fail decryptFileVerified (existing dest)") {
        cipher.decryptFileVerified(fixedBlobKey, decryptBlobId, encFile, existingDest)
      }
      assertArrayEquals(
        "Case '$name' must not overwrite existing destination file",
        preExistingSentinel,
        existingDest.readBytes(),
      )
      assertNoStagedTempFiles(workDir)
    }
  }

  @Test
  fun v2TruncatedFiles_failAtHeaderMidChunkAndWholeChunkBoundariesWithZeroPartialOutput() {
    val cipher = VaultBlobCipher()
    val chunkSize = VaultBlobCipher.MIN_CHUNK_PLAINTEXT_BYTES // 4096 B
    val chunkWireSize = chunkSize + VaultCryptoConstants.GCM_TAG_BYTES // 4112 B
    val blobId = "blob-truncation"
    val plaintext = deterministicBytes(chunkSize * 2 + 250, seed = 33) // 3 chunks

    val out = ByteArrayOutputStream()
    cipher.encryptStream(
      blobKey = fixedBlobKey,
      blobId = blobId,
      input = ByteArrayInputStream(plaintext),
      output = out,
      chunkPlaintextSize = chunkSize,
    )
    val validV2 = out.toByteArray()
    val headerLen = VaultBlobCipher.HEADER_V2_BYTES

    val truncatedLengths = linkedMapOf(
      "empty_0b" to 0,
      "partial_magic_3b" to 3,
      "prefix_only_5b" to 5,
      "partial_header_12b" to 12,
      "header_minus_1_24b" to headerLen - 1,
      "header_only_no_chunks_25b" to headerLen,
      "chunk0_shorter_than_tag" to headerLen + 10,
      "chunk0_mid" to headerLen + 500,
      "whole_chunk_truncation_after_chunk0" to headerLen + chunkWireSize,
      "chunk1_mid" to headerLen + chunkWireSize + 500,
      "whole_chunk_truncation_missing_final_chunk" to headerLen + chunkWireSize * 2,
      "final_chunk_shorter_than_tag" to headerLen + chunkWireSize * 2 + 8,
      "final_chunk_minus_1b" to validV2.size - 1,
    )

    val workDir = tempFolder.newFolder("v2_truncation")
    for ((name, length) in truncatedLengths) {
      val truncated = validV2.copyOf(length)
      val encFile = File(workDir, "$name.vblob").apply { writeBytes(truncated) }
      val destFile = File(workDir, "$name.out")

      assertThrowsVaultTamper("Truncated case '$name' (len=$length) must throw VaultTamperException") {
        cipher.decryptFileVerified(fixedBlobKey, blobId, encFile, destFile)
      }
      assertFalse("Truncated case '$name' must leave zero output file", destFile.exists())
      assertNoStagedTempFiles(workDir)
    }
  }

  @Test
  fun staticCheck_vaultBlobCipherSourceDoesNotCallFullFileReadBytes() {
    val candidates = listOf(
      File("src/main/java/com/theperfect/core/security/VaultBlobCipher.kt"),
      File("core-security/src/main/java/com/theperfect/core/security/VaultBlobCipher.kt"),
    )
    val sourceFile = candidates.firstOrNull { it.isFile }
    assertNotNull("VaultBlobCipher.kt must be located for static verification", sourceFile)
    val content = sourceFile!!.readText(Charsets.UTF_8)
    assertFalse(
      "VaultBlobCipher.kt must not call full-file readBytes()",
      content.contains("readBytes("),
    )
  }

  private fun buildLegacyV1Payload(
    blobKey: ByteArray,
    blobId: String,
    iv: ByteArray,
    plaintext: ByteArray,
  ): ByteArray {
    val header = ByteArray(VaultBlobCipher.HEADER_V1_BYTES)
    "TPVB".toByteArray(Charsets.US_ASCII).copyInto(header, destinationOffset = 0)
    header[4] = VaultBlobCipher.FORMAT_VERSION_V1
    iv.copyInto(header, destinationOffset = 5)

    val idBytes = blobId.toByteArray(Charsets.UTF_8)
    val aad = ByteArray(header.size + 1 + idBytes.size).apply {
      header.copyInto(this, destinationOffset = 0)
      this[header.size] = '|'.code.toByte()
      idBytes.copyInto(this, destinationOffset = header.size + 1)
    }

    val cipher = Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION)
    cipher.init(
      Cipher.ENCRYPT_MODE,
      SecretKeySpec(blobKey, "AES"),
      GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv),
    )
    cipher.updateAAD(aad)
    val ciphertextWithTag = cipher.doFinal(plaintext)
    return ByteArray(header.size + ciphertextWithTag.size).apply {
      header.copyInto(this, destinationOffset = 0)
      ciphertextWithTag.copyInto(this, destinationOffset = header.size)
    }
  }

  private fun writeDeterministicLargeFileAndDigest(file: File, totalBytes: Int): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(64 * 1024)
    var remaining = totalBytes
    var blockIndex = 0
    FileOutputStream(file).use { out ->
      while (remaining > 0) {
        val len = minOf(buf.size, remaining)
        for (i in 0 until len) {
          buf[i] = ((i * 31 + blockIndex * 17) and 0xFF).toByte()
        }
        out.write(buf, 0, len)
        digest.update(buf, 0, len)
        remaining -= len
        blockIndex += 1
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  private fun sha256FileStreaming(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(64 * 1024)
    FileInputStream(file).use { input ->
      while (true) {
        val read = input.read(buf)
        if (read == -1) break
        if (read > 0) digest.update(buf, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  private fun deterministicBytes(size: Int, seed: Int): ByteArray =
    ByteArray(size) { idx -> ((idx * 131 + seed * 17) and 0xFF).toByte() }

  private fun flipByte(src: ByteArray, index: Int): ByteArray =
    src.copyOf().apply { this[index] = (this[index].toInt() xor 0x01).toByte() }

  private fun withChunkSize(src: ByteArray, chunkSize: Int): ByteArray =
    src.copyOf().apply {
      this[5] = ((chunkSize ushr 24) and 0xFF).toByte()
      this[6] = ((chunkSize ushr 16) and 0xFF).toByte()
      this[7] = ((chunkSize ushr 8) and 0xFF).toByte()
      this[8] = (chunkSize and 0xFF).toByte()
    }

  private fun readInt32BigEndian(src: ByteArray, offset: Int): Int =
    ((src[offset].toInt() and 0xFF) shl 24) or
      ((src[offset + 1].toInt() and 0xFF) shl 16) or
      ((src[offset + 2].toInt() and 0xFF) shl 8) or
      (src[offset + 3].toInt() and 0xFF)

  private fun assertThrowsVaultTamper(
    message: String = "Expected VaultTamperException",
    block: () -> Unit,
  ): VaultTamperException {
    try {
      block()
    } catch (e: VaultTamperException) {
      return e
    }
    throw AssertionError(message)
  }

  private fun assertNoStagedTempFiles(dir: File) {
    val leftovers = dir.listFiles().orEmpty().filter { it.name.endsWith(".stage.tmp") }
    assertTrue("Unexpected .stage.tmp files left behind: ${leftovers.map { it.name }}", leftovers.isEmpty())
  }

  private class FragmentedInputStream(
    delegate: InputStream,
    private val maxStep: Int,
  ) : FilterInputStream(delegate) {
    override fun read(b: ByteArray, off: Int, len: Int): Int =
      super.read(b, off, minOf(len, maxStep))
  }
}
