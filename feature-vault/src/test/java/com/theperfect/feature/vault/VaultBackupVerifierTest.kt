package com.theperfect.feature.vault

import com.theperfect.core.backup.BackupEntry
import com.theperfect.core.backup.VaultBackupArchive
import com.theperfect.core.data.db.SnapshotBlobRef
import com.theperfect.core.data.db.SnapshotInspection
import com.theperfect.core.model.security.VaultTamperException
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PassphraseWrappedDek
import com.theperfect.core.security.VaultBackupKeyUnwrapper
import com.theperfect.core.security.VaultBlobCipher
import com.theperfect.core.security.VaultKeyEnvelopes
import com.theperfect.core.security.VaultPassphraseMismatchException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultBackupVerifierTest {
  private val passphrase = "backup-pass-2026"
  private val masterDek = ByteArray(32) { (it + 1).toByte() }
  private val blobCipher = VaultBlobCipher()

  private val cachedWrappedDek: PassphraseWrappedDek by lazy {
    PassphraseKeyWrapper().wrapDek(passphrase.toCharArray(), masterDek)
  }

  private fun wrappedDek(): PassphraseWrappedDek = cachedWrappedDek

  private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private val cachedBlobKey: ByteArray by lazy {
    VaultBackupKeyUnwrapper().unwrapKeys(passphrase.toCharArray(), cachedWrappedDek).use { keys ->
      keys.fileBlobKey.copyOf()
    }
  }

  private fun encryptBlob(blobId: String, plaintext: ByteArray): ByteArray =
    blobCipher.encryptBytes(cachedBlobKey, blobId, plaintext)

  private fun backupBytes(
    dir: File,
    wrapped: PassphraseWrappedDek?,
    blobs: Map<String, ByteArray>,
  ): ByteArray {
    val snap = File(dir, "snap.db").apply { writeText("fake-snapshot") }
    val entries = mutableListOf(BackupEntry("db/vault_snapshot.db", snap))
    if (wrapped != null) {
      val env = File(dir, "env.properties")
      FileVaultKeyEnvelopeStore(env).write(VaultKeyEnvelopes(passphraseWrappedDek = wrapped))
      entries += BackupEntry("keys/key_envelopes.properties", env)
    }
    blobs.forEach { (relPath, data) ->
      val f = File(dir, "src-$relPath").apply {
        parentFile?.mkdirs()
        writeBytes(data)
      }
      entries += BackupEntry("blobs/$relPath", f)
    }
    return ByteArrayOutputStream().also { VaultBackupArchive.write(it, entries) }.toByteArray()
  }

  @Test
  fun correctPassphrase_extractsAndAuthenticatesAllBlobs() {
    val dir = createTempDirectory("verifier-ok").toFile()
    val plain = "hello encrypted vault".toByteArray(Charsets.UTF_8)
    val enc = encryptBlob("item-1", plain)
    val ref = SnapshotBlobRef("item-1", "a.bin", plain.size.toLong(), sha256Hex(plain))
    val bytes = backupBytes(dir, wrappedDek(), mapOf("a.bin" to enc))
    var probed = false
    val verified = VaultBackupVerifier { _, key ->
      probed = true
      SnapshotInspection(integrityOk = key.isNotEmpty(), expectedBlobs = listOf(ref))
    }.verify(ByteArrayInputStream(bytes), File(dir, "staging"), passphrase.toCharArray())
    assertTrue(probed)
    assertTrue(verified.snapshot.isFile)
    assertEquals(1, verified.blobCount)
  }

  @Test(expected = VaultBackupRestoreException::class)
  fun tamperedBlob_isRejectedByAeadAuthentication() {
    val dir = createTempDirectory("verifier-tamper").toFile()
    val plain = "authentic content".toByteArray(Charsets.UTF_8)
    val tampered = encryptBlob("item-1", plain).copyOf().apply {
      this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte()
    }
    val ref = SnapshotBlobRef("item-1", "a.bin", plain.size.toLong(), sha256Hex(plain))
    val bytes = backupBytes(dir, wrappedDek(), mapOf("a.bin" to tampered))
    VaultBackupVerifier { _, _ ->
      SnapshotInspection(integrityOk = true, expectedBlobs = listOf(ref))
    }.verify(ByteArrayInputStream(bytes), File(dir, "staging"), passphrase.toCharArray())
  }

  @Test(expected = VaultBackupRestoreException::class)
  fun missingExpectedBlob_isRejected() {
    val dir = createTempDirectory("verifier-missing").toFile()
    val ref = SnapshotBlobRef("item-1", "a.bin", 5L, sha256Hex("hello".toByteArray()))
    val bytes = backupBytes(dir, wrappedDek(), emptyMap())
    VaultBackupVerifier { _, _ ->
      SnapshotInspection(integrityOk = true, expectedBlobs = listOf(ref))
    }.verify(ByteArrayInputStream(bytes), File(dir, "staging"), passphrase.toCharArray())
  }

  @Test(expected = VaultBackupRestoreException::class)
  fun unexpectedExtraBlob_isRejected() {
    val dir = createTempDirectory("verifier-extra").toFile()
    val plain = "hello".toByteArray()
    val enc = encryptBlob("item-1", plain)
    val bytes = backupBytes(dir, wrappedDek(), mapOf("extra.bin" to enc))
    VaultBackupVerifier { _, _ ->
      SnapshotInspection(integrityOk = true, expectedBlobs = emptyList())
    }.verify(ByteArrayInputStream(bytes), File(dir, "staging"), passphrase.toCharArray())
  }

  @Test(expected = VaultBackupRestoreException::class)
  fun duplicateBlobPath_isRejected() {
    val dir = createTempDirectory("verifier-dup").toFile()
    val plain = "hello".toByteArray()
    val enc = encryptBlob("item-1", plain)
    val ref1 = SnapshotBlobRef("item-1", "a.bin", plain.size.toLong(), sha256Hex(plain))
    val ref2 = SnapshotBlobRef("item-2", "A.bin", plain.size.toLong(), sha256Hex(plain))
    val bytes = backupBytes(dir, wrappedDek(), mapOf("a.bin" to enc))
    VaultBackupVerifier { _, _ ->
      SnapshotInspection(integrityOk = true, expectedBlobs = listOf(ref1, ref2))
    }.verify(ByteArrayInputStream(bytes), File(dir, "staging"), passphrase.toCharArray())
  }

  @Test(expected = VaultBackupRestoreException::class)
  fun sha256Mismatch_isRejected() {
    val dir = createTempDirectory("verifier-sha").toFile()
    val plain = "hello".toByteArray()
    val enc = encryptBlob("item-1", plain)
    val ref = SnapshotBlobRef("item-1", "a.bin", plain.size.toLong(), "0".repeat(64))
    val bytes = backupBytes(dir, wrappedDek(), mapOf("a.bin" to enc))
    VaultBackupVerifier { _, _ ->
      SnapshotInspection(integrityOk = true, expectedBlobs = listOf(ref))
    }.verify(ByteArrayInputStream(bytes), File(dir, "staging"), passphrase.toCharArray())
  }

  @Test(expected = VaultPassphraseMismatchException::class)
  fun wrongPassphrase_isRejectedBeforeSnapshotIsOpened() {
    val dir = createTempDirectory("verifier-wrong").toFile()
    val bytes = backupBytes(dir, wrappedDek(), emptyMap())
    VaultBackupVerifier { _, _ -> error("probe must not run") }
      .verify(ByteArrayInputStream(bytes), File(dir, "staging"), "wrong-pass-2026".toCharArray())
  }

  @Test(expected = VaultBackupRestoreException::class)
  fun snapshotThatDoesNotOpen_isRejected() {
    val dir = createTempDirectory("verifier-bad").toFile()
    val bytes = backupBytes(dir, wrappedDek(), emptyMap())
    VaultBackupVerifier { _, _ -> SnapshotInspection(integrityOk = false) }
      .verify(ByteArrayInputStream(bytes), File(dir, "staging"), passphrase.toCharArray())
  }

  @Test
  fun outOfRangeBackupIterations_isRejectedWithVaultTamperBeforeProbeAndWipesPassphrase() {
    val wrapped = wrappedDek()
    for (count in listOf(0, -1, 599_999, 1_200_001, Int.MAX_VALUE)) {
      val dir = createTempDirectory("verifier-iter-$count").toFile()
      val bytes = backupBytes(dir, wrapped.copy(iterations = count), emptyMap())
      val pass = passphrase.toCharArray()
      val startNanos = System.nanoTime()
      var thrown: VaultTamperException? = null
      try {
        VaultBackupVerifier { _, _ -> error("snapshot probe must not run for invalid iterations=$count") }
          .verify(ByteArrayInputStream(bytes), File(dir, "staging"), pass)
      } catch (e: VaultTamperException) {
        thrown = e
      }
      val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
      assertNotNull("Expected VaultTamperException for backup iterations=$count", thrown)
      assertTrue("Rejection for backup iterations=$count must happen before PBKDF2 (took ${elapsedMs}ms)", elapsedMs < 1_000L)
      assertTrue("Passphrase buffer must be wiped for backup iterations=$count", pass.all { it == '\u0000' })
    }
  }
}
