package com.theperfect.feature.vault

import com.theperfect.core.backup.BackupEntry
import com.theperfect.core.backup.VaultBackupArchive
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PassphraseWrappedDek
import com.theperfect.core.security.VaultKeyEnvelopes
import com.theperfect.core.security.VaultPassphraseMismatchException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultBackupVerifierTest {
  private val passphrase = "backup-pass-2026"

  private fun wrappedDek(): PassphraseWrappedDek =
    PassphraseKeyWrapper().wrapDek(passphrase.toCharArray(), ByteArray(32) { (it + 1).toByte() })

  private fun backupBytes(dir: File, wrapped: PassphraseWrappedDek?): ByteArray {
    val snap = File(dir, "snap.db").apply { writeText("fake-snapshot") }
    val entries = mutableListOf(BackupEntry("db/vault_snapshot.db", snap))
    if (wrapped != null) {
      val env = File(dir, "env.properties")
      FileVaultKeyEnvelopeStore(env).write(VaultKeyEnvelopes(passphraseWrappedDek = wrapped))
      entries += BackupEntry("keys/key_envelopes.properties", env)
    }
    entries += BackupEntry("blobs/a.bin", File(dir, "blob.bin").apply { writeText("blob") })
    return ByteArrayOutputStream().also { VaultBackupArchive.write(it, entries) }.toByteArray()
  }

  @Test
  fun correctPassphrase_extractsAndVerifiesSnapshot() {
    val dir = createTempDirectory("verifier-ok").toFile()
    val bytes = backupBytes(dir, wrappedDek())
    var probed = false
    val verified = VaultBackupVerifier { _, key ->
      probed = true
      key.isNotEmpty()
    }.verify(ByteArrayInputStream(bytes), File(dir, "staging"), passphrase.toCharArray())
    assertTrue(probed)
    assertTrue(verified.snapshot.isFile)
    assertEquals(1, verified.blobCount)
  }

  @Test(expected = VaultPassphraseMismatchException::class)
  fun wrongPassphrase_isRejectedBeforeSnapshotIsOpened() {
    val dir = createTempDirectory("verifier-wrong").toFile()
    val bytes = backupBytes(dir, wrappedDek())
    VaultBackupVerifier { _, _ -> error("probe must not run") }
      .verify(ByteArrayInputStream(bytes), File(dir, "staging"), "wrong-pass-2026".toCharArray())
  }

  @Test(expected = VaultBackupRestoreException::class)
  fun snapshotThatDoesNotOpen_isRejected() {
    val dir = createTempDirectory("verifier-bad").toFile()
    val bytes = backupBytes(dir, wrappedDek())
    VaultBackupVerifier { _, _ -> false }
      .verify(ByteArrayInputStream(bytes), File(dir, "staging"), passphrase.toCharArray())
  }
}
