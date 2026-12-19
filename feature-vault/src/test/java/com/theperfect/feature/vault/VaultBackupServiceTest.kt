package com.theperfect.feature.vault

import com.theperfect.core.security.VaultKeyEnvelopeStore
import com.theperfect.core.security.VaultKeyEnvelopes
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.fail
import org.junit.Test

class VaultBackupServiceTest {
  @Test
  fun exportTo_refusesWithoutPassphraseEnvelope_andNeverWritesSnapshot() {
    val root = kotlin.io.path.createTempDirectory("vault-backup-test").toFile()
    try {
      val emptyStore = object : VaultKeyEnvelopeStore {
        override fun read(): VaultKeyEnvelopes? = null
        override fun write(envelopes: VaultKeyEnvelopes) = Unit
        override fun clear() = Unit
      }
      val service = VaultBackupService(
        envelopeStore = emptyStore,
        vaultBlobsDir = File(root, "blobs"),
        stagingDir = File(root, "staging"),
        writeSnapshot = { _: File -> fail("snapshot must not be written without a passphrase envelope") },
      )
      try {
        service.exportTo(ByteArrayOutputStream())
        fail("expected VaultBackupUnavailableException")
      } catch (expected: VaultBackupUnavailableException) {
        // expected: no passphrase envelope means no backup
      }
    } finally {
      root.deleteRecursively()
    }
  }
}
