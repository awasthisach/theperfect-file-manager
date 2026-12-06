package com.theperfect.core.security

import com.theperfect.core.model.security.VaultTamperException
import java.io.File
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultBlobCipherAndSubkeyTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun hkdfSubkeys_areDeterministicAndDomainSeparatedFromMasterDekAndEachOther() {
    val masterDek = ByteArray(32) { idx -> (idx + 11).toByte() }
    val dbKey1 = VaultSubkeyDeriver.deriveDatabaseKey(masterDek)
    val dbKey2 = VaultSubkeyDeriver.deriveDatabaseKey(masterDek)
    val blobKey = VaultSubkeyDeriver.deriveFileBlobKey(masterDek)

    assertArrayEquals(dbKey1, dbKey2)
    assertFalse("DB subkey must differ from master DEK", masterDek.contentEquals(dbKey1))
    assertFalse("Blob subkey must differ from master DEK", masterDek.contentEquals(blobKey))
    assertFalse("DB subkey and file blob subkey must be domain-separated", dbKey1.contentEquals(blobKey))
  }

  @Test
  fun blobCipher_encryptsWithFreshIvDetectsTamperingAndBlobSwapWithZeroPartialOutput() {
    val blobKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val cipher = VaultBlobCipher()
    val plaintext = "Confidential tax document bytes 2026".toByteArray(Charsets.UTF_8)

    val enc1 = cipher.encryptBytes(blobKey, blobId = "blob-1", plaintext = plaintext)
    val enc2 = cipher.encryptBytes(blobKey, blobId = "blob-1", plaintext = plaintext)
    assertFalse("Identical plaintext must produce distinct ciphertexts (fresh random IV)", enc1.contentEquals(enc2))

    val decrypted = cipher.decryptBytes(blobKey, blobId = "blob-1", encryptedPayload = enc1)
    assertArrayEquals(plaintext, decrypted)

    // 1. Blob-ID swap attack (AAD mismatch) must fail authentication.
    var swapError: VaultTamperException? = null
    try {
      cipher.decryptBytes(blobKey, blobId = "blob-2", encryptedPayload = enc1)
    } catch (e: VaultTamperException) {
      swapError = e
    }
    assertNotNull("Swapped blobId AAD must fail AEAD verification", swapError)

    // 2. 1-bit flip in ciphertext/tag must fail AND write zero output file on disk.
    val workDir = tempFolder.newFolder("blob_tamper")
    val tamperedFile = File(workDir, "blob-1.enc").apply {
      val flipped = enc1.copyOf().apply {
        val last = size - 1
        this[last] = (this[last].toInt() xor 0x01).toByte()
      }
      writeBytes(flipped)
    }
    val destFile = File(workDir, "decrypted_output.bin")

    var tamperError: VaultTamperException? = null
    try {
      cipher.decryptFileVerified(blobKey, blobId = "blob-1", encryptedFile = tamperedFile, destinationFile = destFile)
    } catch (e: VaultTamperException) {
      tamperError = e
    }
    assertNotNull("Tampered blob file must throw VaultTamperException", tamperError)
    assertFalse("Failed decryption must leave ZERO partial plaintext output on disk", destFile.exists())

    // 3. Valid encrypted file decrypts cleanly to destination.
    val validFile = File(workDir, "blob-valid.enc").apply { writeBytes(enc1) }
    cipher.decryptFileVerified(blobKey, blobId = "blob-1", encryptedFile = validFile, destinationFile = destFile)
    assertTrue(destFile.exists())
    assertArrayEquals(plaintext, destFile.readBytes())
  }
}
