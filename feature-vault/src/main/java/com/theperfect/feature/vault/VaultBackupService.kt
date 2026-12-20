package com.theperfect.feature.vault

import com.theperfect.core.security.VaultKeyEnvelopeStore
import java.io.File
import java.io.OutputStream

class VaultBackupUnavailableException(message: String) : IllegalStateException(message)

/**
 * Vault का encrypted backup बनाने की सेवा। passphrase envelope के बिना backup नहीं बनता,
 * क्योंकि Keystore से बंधी key archive में कभी नहीं जाती।
 */
class VaultBackupService(
  private val envelopeStore: VaultKeyEnvelopeStore,
  private val vaultBlobsDir: File,
  private val stagingDir: File,
  private val writeSnapshot: (target: File) -> Unit,
) {
  fun exportTo(output: OutputStream) {
    val passphraseWrappedDek = envelopeStore.read()?.passphraseWrappedDek
      ?: throw VaultBackupUnavailableException(
        "Passphrase सेट नहीं है। पहले passphrase बनाइए, फिर backup लीजिए।",
      )
    stagingDir.mkdirs()
    VaultBackupExporter(vaultBlobsDir, stagingDir).export(output, passphraseWrappedDek, writeSnapshot)
  }
}
