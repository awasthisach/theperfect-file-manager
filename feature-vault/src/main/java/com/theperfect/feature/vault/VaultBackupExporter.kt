package com.theperfect.feature.vault

import com.theperfect.core.backup.BackupEntry
import com.theperfect.core.backup.VaultBackupArchive
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.PassphraseWrappedDek
import com.theperfect.core.security.VaultKeyEnvelopes
import java.io.File
import java.io.OutputStream

import java.nio.file.Files

/**
 * Vault का encrypted backup archive बनाता है। इसमें जाते हैं: SQLCipher snapshot, vault blobs
 * (अधूरी .tmp फ़ाइलें छोड़ी जाती हैं), और सिर्फ़ passphrase-wrapped envelope।
 * Keystore से बंधी key कभी archive में नहीं जाती। Staging फ़ाइलें हर हाल में मिटाई जाती हैं।
 */
internal class VaultBackupExporter(
  private val vaultBlobsDir: File,
  private val stagingDir: File,
) {
  fun export(
    output: OutputStream,
    passphraseWrappedDek: PassphraseWrappedDek,
    writeSnapshot: (target: File) -> Unit,
  ) {
    require(stagingDir.isDirectory) { "Staging directory missing." }
    // Clean up any orphaned files left behind by an interrupted prior export (NEW-001).
    stagingDir.listFiles()?.forEach { it.deleteRecursively() }
    val runDir = Files.createTempDirectory(stagingDir.toPath(), "export-").toFile()
    val dbSnapshot = File(runDir, "vault_snapshot.db")
    val envelopeFile = File(runDir, "key_envelopes.properties")
    try {
      writeSnapshot(dbSnapshot)
      FileVaultKeyEnvelopeStore(envelopeFile).write(
        VaultKeyEnvelopes(passphraseWrappedDek = passphraseWrappedDek),
      )
      val entries = mutableListOf(
        BackupEntry("db/vault_snapshot.db", dbSnapshot),
        BackupEntry("keys/key_envelopes.properties", envelopeFile),
      )
      entries += blobEntries()
      VaultBackupArchive.write(output, entries)
    } finally {
      runDir.deleteRecursively()
    }
  }

  private fun blobEntries(): List<BackupEntry> {
    if (!vaultBlobsDir.isDirectory) return emptyList()
    return vaultBlobsDir.walkTopDown()
      .filter { it.isFile && !it.name.startsWith(".") && !it.name.endsWith(".tmp") }
      .map { BackupEntry("blobs/" + it.relativeTo(vaultBlobsDir).invariantSeparatorsPath, it) }
      .toList()
  }
}
