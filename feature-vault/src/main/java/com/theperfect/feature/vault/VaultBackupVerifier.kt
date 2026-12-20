package com.theperfect.feature.vault

import com.theperfect.core.backup.VaultBackupArchive
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.VaultBackupKeyUnwrapper
import java.io.File
import java.io.InputStream
import java.util.Arrays

class VaultBackupRestoreException(message: String) : IllegalStateException(message)

/**
 * Backup को staging में खोलकर जाँचता है: passphrase से key, और snapshot का integrity।
 * live vault, live Keystore और live envelope को नहीं छूता। Passphrase काम के बाद मिटाया जाता है।
 */
internal class VaultBackupVerifier(
  private val unwrapper: VaultBackupKeyUnwrapper = VaultBackupKeyUnwrapper(),
  private val snapshotPasses: (File, ByteArray) -> Boolean,
) {
  data class Verified(val snapshot: File, val blobsDir: File, val blobCount: Int)

  fun verify(input: InputStream, stagingDir: File, passphrase: CharArray): Verified {
    try {
      require(stagingDir.list().isNullOrEmpty()) { "Staging directory must be empty." }
      stagingDir.mkdirs()
      VaultBackupArchive.extract(input, stagingDir)
      val snapshot = File(stagingDir, "db/vault_snapshot.db")
      val envelopeFile = File(stagingDir, "keys/key_envelopes.properties")
      if (!snapshot.isFile || !envelopeFile.isFile) {
        throw VaultBackupRestoreException("Backup में ज़रूरी फ़ाइलें नहीं हैं।")
      }
      val wrapped = FileVaultKeyEnvelopeStore(envelopeFile).read()?.passphraseWrappedDek
        ?: throw VaultBackupRestoreException("Backup में passphrase envelope नहीं है।")
      val key = unwrapper.unwrapDatabaseKey(passphrase, wrapped)
      try {
        if (!snapshotPasses(snapshot, key)) {
          throw VaultBackupRestoreException("Backup का snapshot नहीं खुला। फ़ाइल या passphrase जाँचें।")
        }
      } finally {
        Arrays.fill(key, 0.toByte())
      }
      val blobsDir = File(stagingDir, "blobs")
      val blobCount = blobsDir.walkTopDown().count { it.isFile }
      return Verified(snapshot, blobsDir, blobCount)
    } finally {
      Arrays.fill(passphrase, '\u0000')
    }
  }
}
