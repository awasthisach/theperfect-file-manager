package com.theperfect.core.security

import com.theperfect.core.model.security.VaultTamperException
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
 * - Header: magic `"TPVB"` (4 bytes) + version `0x01` (1 byte) + fresh 12-byte IV.
 * - Associated Data (AAD) binds header + `blobId`, preventing blob-swap attacks.
 * - On decryption failure / tampering: throws [VaultTamperException] and produces ZERO partial output.
 */
class VaultBlobCipher(
  private val secureRandom: SecureRandom = SecureRandom(),
) {
  fun encryptBytes(
    blobKey: ByteArray,
    blobId: String,
    plaintext: ByteArray,
  ): ByteArray {
    require(blobKey.size == VaultCryptoConstants.MASTER_DEK_BYTES) { "Blob key must be 32 bytes." }
    require(blobId.isNotBlank()) { "blobId must not be blank." }

    val iv = ByteArray(VaultCryptoConstants.GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
    val header = ByteArray(HEADER_BYTES)
    MAGIC.copyInto(header, destinationOffset = 0)
    header[4] = FORMAT_VERSION
    iv.copyInto(header, destinationOffset = 5)

    val cipher = Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION)
    cipher.init(
      Cipher.ENCRYPT_MODE,
      SecretKeySpec(blobKey, "AES"),
      GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv),
    )
    cipher.updateAAD(buildAad(header, blobId))
    val ciphertextWithTag = cipher.doFinal(plaintext)

    return ByteArray(header.size + ciphertextWithTag.size).apply {
      header.copyInto(this, destinationOffset = 0)
      ciphertextWithTag.copyInto(this, destinationOffset = header.size)
    }
  }

  fun decryptBytes(
    blobKey: ByteArray,
    blobId: String,
    encryptedPayload: ByteArray,
  ): ByteArray {
    require(blobKey.size == VaultCryptoConstants.MASTER_DEK_BYTES) { "Blob key must be 32 bytes." }
    require(blobId.isNotBlank()) { "blobId must not be blank." }

    if (encryptedPayload.size < HEADER_BYTES + VaultCryptoConstants.GCM_TAG_BYTES) {
      throw VaultTamperException("Encrypted vault blob is truncated.")
    }
    for (i in MAGIC.indices) {
      if (encryptedPayload[i] != MAGIC[i]) {
        throw VaultTamperException("Invalid vault blob magic header.")
      }
    }
    if (encryptedPayload[4] != FORMAT_VERSION) {
      throw VaultTamperException("Unsupported vault blob format version.")
    }

    val header = encryptedPayload.copyOfRange(0, HEADER_BYTES)
    val iv = encryptedPayload.copyOfRange(5, HEADER_BYTES)
    val ciphertextWithTag = encryptedPayload.copyOfRange(HEADER_BYTES, encryptedPayload.size)

    val cipher = Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION)
    cipher.init(
      Cipher.DECRYPT_MODE,
      SecretKeySpec(blobKey, "AES"),
      GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv),
    )
    cipher.updateAAD(buildAad(header, blobId))
    return try {
      cipher.doFinal(ciphertextWithTag)
    } catch (badTag: AEADBadTagException) {
      throw VaultTamperException("Vault blob failed AEAD integrity verification.", badTag)
    }
  }

  /**
   * Decrypts an encrypted blob file to [destinationFile] atomically:
   * plaintext is only written to disk AFTER full AEAD authentication succeeds.
   * On any tamper error, [destinationFile] is NOT created or modified.
   */
  fun decryptFileVerified(
    blobKey: ByteArray,
    blobId: String,
    encryptedFile: File,
    destinationFile: File,
  ) {
    val encryptedBytes = encryptedFile.readBytes()
    val plaintext = decryptBytes(blobKey, blobId, encryptedBytes)
    val parent = destinationFile.parentFile ?: error("Destination file must have a parent directory.")
    parent.mkdirs()
    val tmp = File(parent, ".${destinationFile.name}.stage.tmp")
    try {
      tmp.writeBytes(plaintext)
      Files.move(
        tmp.toPath(),
        destinationFile.toPath(),
        StandardCopyOption.REPLACE_EXISTING,
        StandardCopyOption.ATOMIC_MOVE,
      )
    } catch (e: Exception) {
      tmp.delete()
      throw e
    } finally {
      Arrays.fill(plaintext, 0.toByte())
    }
  }

  private fun buildAad(header: ByteArray, blobId: String): ByteArray {
    val idBytes = blobId.toByteArray(Charsets.UTF_8)
    return ByteArray(header.size + 1 + idBytes.size).apply {
      header.copyInto(this, destinationOffset = 0)
      this[header.size] = '|'.code.toByte()
      idBytes.copyInto(this, destinationOffset = header.size + 1)
    }
  }

  companion object {
    private val MAGIC: ByteArray = byteArrayOf('T'.code.toByte(), 'P'.code.toByte(), 'V'.code.toByte(), 'B'.code.toByte())
    private const val FORMAT_VERSION: Byte = 1
    private const val HEADER_BYTES: Int = 4 + 1 + VaultCryptoConstants.GCM_IV_BYTES
  }
}
