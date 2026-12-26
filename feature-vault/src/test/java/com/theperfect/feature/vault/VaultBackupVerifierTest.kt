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

  @Test(expected = VaultBackupRestoreException::class)
  fun missingManifest_isRejectedBeforeSnapshotProbe() {
    val dir = createTempDirectory("verifier-no-manifest").toFile()
    val env = File(dir, "env.properties")
    FileVaultKeyEnvelopeStore(env).write(VaultKeyEnvelopes(passphraseWrappedDek = wrappedDek()))
    val raw = ByteArrayOutputStream().apply {
      java.util.zip.ZipOutputStream(this).use { zip ->
        zip.putNextEntry(java.util.zip.ZipEntry("db/vault_snapshot.db"))
        zip.write("fake-snapshot".toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.putNextEntry(java.util.zip.ZipEntry("keys/key_envelopes.properties"))
        zip.write(env.readBytes())
        zip.closeEntry()
      }
    }.toByteArray()
    VaultBackupVerifier { _, _ -> error("snapshot probe must not run without manifest") }
      .verify(ByteArrayInputStream(raw), File(dir, "staging"), passphrase.toCharArray())
  }

  @Test
  fun unsupportedOrMalformedManifestVersion_isRejectedBeforeSnapshotProbe() {
    for (manifestBody in listOf("", "format_version=\n", "format_version=abc\n", "format_version=2\n", "format_version=0\n")) {
      val dir = createTempDirectory("verifier-bad-manifest").toFile()
      val env = File(dir, "env.properties")
      FileVaultKeyEnvelopeStore(env).write(VaultKeyEnvelopes(passphraseWrappedDek = wrappedDek()))
      val raw = ByteArrayOutputStream().apply {
        java.util.zip.ZipOutputStream(this).use { zip ->
          zip.putNextEntry(java.util.zip.ZipEntry("manifest.txt"))
          zip.write(manifestBody.toByteArray(Charsets.UTF_8))
          zip.closeEntry()
          zip.putNextEntry(java.util.zip.ZipEntry("db/vault_snapshot.db"))
          zip.write("fake-snapshot".toByteArray(Charsets.UTF_8))
          zip.closeEntry()
          zip.putNextEntry(java.util.zip.ZipEntry("keys/key_envelopes.properties"))
          zip.write(env.readBytes())
          zip.closeEntry()
        }
      }.toByteArray()
      var rejected = false
      try {
        VaultBackupVerifier { _, _ -> error("snapshot probe must not run for manifest='$manifestBody'") }
          .verify(ByteArrayInputStream(raw), File(dir, "staging"), passphrase.toCharArray())
      } catch (_: VaultBackupRestoreException) {
        rejected = true
      }
      assertTrue("Expected rejection for manifest='$manifestBody'", rejected)
    }
  }

  @Test(expected = VaultBackupRestoreException::class)
  fun missingDatabaseSnapshot_isRejected() {
    val dir = createTempDirectory("verifier-no-db").toFile()
    val env = File(dir, "env.properties")
    FileVaultKeyEnvelopeStore(env).write(VaultKeyEnvelopes(passphraseWrappedDek = wrappedDek()))
    val bytes = ByteArrayOutputStream().also {
      VaultBackupArchive.write(it, listOf(BackupEntry("keys/key_envelopes.properties", env)))
    }.toByteArray()
    VaultBackupVerifier { _, _ -> error("snapshot probe must not run when DB is missing") }
      .verify(ByteArrayInputStream(bytes), File(dir, "staging"), passphrase.toCharArray())
  }

  @Test(expected = VaultBackupRestoreException::class)
  fun missingKeyEnvelope_isRejected() {
    val dir = createTempDirectory("verifier-no-env").toFile()
    val bytes = backupBytes(dir, wrapped = null, blobs = emptyMap())
    VaultBackupVerifier { _, _ -> error("snapshot probe must not run when envelope is missing") }
      .verify(ByteArrayInputStream(bytes), File(dir, "staging"), passphrase.toCharArray())
  }

  @Test
  fun oversizedManifest_isRejectedBeforeSnapshotProbe() {
    val dir = createTempDirectory("verifier-huge-manifest").toFile()
    val env = File(dir, "env.properties")
    FileVaultKeyEnvelopeStore(env).write(VaultKeyEnvelopes(passphraseWrappedDek = wrappedDek()))
    val oversizedManifest = "format_version=1\n# " + "A".repeat(4096) + "\n"
    val raw = ByteArrayOutputStream().apply {
      java.util.zip.ZipOutputStream(this).use { zip ->
        zip.putNextEntry(java.util.zip.ZipEntry("manifest.txt"))
        zip.write(oversizedManifest.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.putNextEntry(java.util.zip.ZipEntry("db/vault_snapshot.db"))
        zip.write("fake-snapshot".toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.putNextEntry(java.util.zip.ZipEntry("keys/key_envelopes.properties"))
        zip.write(env.readBytes())
        zip.closeEntry()
      }
    }.toByteArray()
    val staging = File(dir, "staging")
    var rejected = false
    try {
      VaultBackupVerifier { _, _ -> error("snapshot probe must not run for oversized manifest") }
        .verify(ByteArrayInputStream(raw), staging, passphrase.toCharArray())
    } catch (_: IllegalArgumentException) {
      rejected = true
    }
    assertTrue("Expected extraction-time IllegalArgumentException for oversized manifest", rejected)
    assertTrue("Staging directory must remain empty after rejection", staging.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun extraDatabaseSidecarOrUnexpectedRootFile_isRejectedBeforeSnapshotProbe() {
    val badEntries = listOf(
      "db/vault_snapshot.db-wal" to "wal-bytes",
      "db/vault_snapshot.db-journal" to "journal-bytes",
      "keys/extra.properties" to "k=v",
      "unexpected.txt" to "junk",
    )
    for ((extraName, extraBody) in badEntries) {
      val dir = createTempDirectory("verifier-extra-entry").toFile()
      val env = File(dir, "env.properties")
      FileVaultKeyEnvelopeStore(env).write(VaultKeyEnvelopes(passphraseWrappedDek = wrappedDek()))
      val raw = ByteArrayOutputStream().apply {
        java.util.zip.ZipOutputStream(this).use { zip ->
          zip.putNextEntry(java.util.zip.ZipEntry("manifest.txt"))
          zip.write("format_version=1\n".toByteArray(Charsets.UTF_8))
          zip.closeEntry()
          zip.putNextEntry(java.util.zip.ZipEntry("db/vault_snapshot.db"))
          zip.write("fake-snapshot".toByteArray(Charsets.UTF_8))
          zip.closeEntry()
          zip.putNextEntry(java.util.zip.ZipEntry("keys/key_envelopes.properties"))
          zip.write(env.readBytes())
          zip.closeEntry()
          zip.putNextEntry(java.util.zip.ZipEntry(extraName))
          zip.write(extraBody.toByteArray(Charsets.UTF_8))
          zip.closeEntry()
        }
      }.toByteArray()
      var rejected = false
      try {
        VaultBackupVerifier { _, _ -> error("snapshot probe must not run for extra entry '$extraName'") }
          .verify(ByteArrayInputStream(raw), File(dir, "staging"), passphrase.toCharArray())
      } catch (_: VaultBackupRestoreException) {
        rejected = true
      }
      assertTrue("Expected rejection for extra archive entry '$extraName'", rejected)
    }
  }

  @Test
  fun ambiguousManifestFormats_areRejectedBeforeSnapshotProbe() {
    val badManifests = listOf(
      "format_version=99\nformat_version=1\n",
      "format_version=+1\n",
      "format_version=01\n",
      "format_version=1\nextra_key=foo\n",
      "format_version:1\n",
    )
    for (body in badManifests) {
      val dir = createTempDirectory("verifier-ambig-manifest").toFile()
      val env = File(dir, "env.properties")
      FileVaultKeyEnvelopeStore(env).write(VaultKeyEnvelopes(passphraseWrappedDek = wrappedDek()))
      val raw = ByteArrayOutputStream().apply {
        java.util.zip.ZipOutputStream(this).use { zip ->
          zip.putNextEntry(java.util.zip.ZipEntry("manifest.txt"))
          zip.write(body.toByteArray(Charsets.UTF_8))
          zip.closeEntry()
          zip.putNextEntry(java.util.zip.ZipEntry("db/vault_snapshot.db"))
          zip.write("fake-snapshot".toByteArray(Charsets.UTF_8))
          zip.closeEntry()
          zip.putNextEntry(java.util.zip.ZipEntry("keys/key_envelopes.properties"))
          zip.write(env.readBytes())
          zip.closeEntry()
        }
      }.toByteArray()
      var rejected = false
      try {
        VaultBackupVerifier { _, _ -> error("snapshot probe must not run for ambiguous manifest '$body'") }
          .verify(ByteArrayInputStream(raw), File(dir, "staging"), passphrase.toCharArray())
      } catch (_: VaultBackupRestoreException) {
        rejected = true
      }
      assertTrue("Expected rejection for ambiguous manifest '$body'", rejected)
    }
  }

  @Test
  fun oversizedKeyEnvelope_isRejectedAtExtractionBeforeSnapshotProbe() {
    val dir = createTempDirectory("verifier-huge-env").toFile()
    val oversizedEnv = "pw.kdf=PBKDF2WithHmacSHA256\n# " + "B".repeat(20 * 1024) + "\n"
    val raw = ByteArrayOutputStream().apply {
      java.util.zip.ZipOutputStream(this).use { zip ->
        zip.putNextEntry(java.util.zip.ZipEntry("manifest.txt"))
        zip.write("format_version=1\n".toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.putNextEntry(java.util.zip.ZipEntry("db/vault_snapshot.db"))
        zip.write("fake-snapshot".toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.putNextEntry(java.util.zip.ZipEntry("keys/key_envelopes.properties"))
        zip.write(oversizedEnv.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
      }
    }.toByteArray()
    val staging = File(dir, "staging")
    var rejected = false
    try {
      VaultBackupVerifier { _, _ -> error("snapshot probe must not run for oversized envelope") }
        .verify(ByteArrayInputStream(raw), staging, passphrase.toCharArray())
    } catch (_: IllegalArgumentException) {
      rejected = true
    }
    assertTrue("Expected extraction-time IllegalArgumentException for oversized key envelope", rejected)
    assertTrue("Staging directory must remain empty after rejection", staging.listFiles().orEmpty().isEmpty())
  }
}
