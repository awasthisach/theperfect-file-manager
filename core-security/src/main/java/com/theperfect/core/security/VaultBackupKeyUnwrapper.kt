package com.theperfect.core.security

import java.io.Closeable
import java.util.Arrays

/**
 * Holds derived DB and blob subkeys unwrapped from a backup envelope.
 * Callers must call [close] / [wipe] after verification completes.
 */
class BackupUnwrappedKeys(
  val databaseKey: ByteArray,
  val fileBlobKey: ByteArray,
) : Closeable {
  fun wipe() {
    Arrays.fill(databaseKey, 0.toByte())
    Arrays.fill(fileBlobKey, 0.toByte())
  }

  override fun close() {
    wipe()
  }
}

/**
 * Backup archive के passphrase envelope से DB और blob keys निकालता है। यह live Keystore या live
 * envelope store को नहीं छूता। Master DEK और handle काम के बाद मिटाए जाते हैं।
 */
class VaultBackupKeyUnwrapper(
  private val passphraseKeyWrapper: PassphraseKeyWrapper = PassphraseKeyWrapper(),
) {
  /** लौटाई गई DB key की ज़िम्मेदारी caller की है; इस्तेमाल के बाद उसे मिटाना होगा। */
  fun unwrapDatabaseKey(passphrase: CharArray, wrapped: PassphraseWrappedDek): ByteArray {
    unwrapKeys(passphrase, wrapped).use { keys ->
      return keys.databaseKey.copyOf()
    }
  }

  /** लौटाई गई दोनों keys की ज़िम्मेदारी caller की है; इस्तेमाल के बाद [BackupUnwrappedKeys.close] करें। */
  fun unwrapKeys(passphrase: CharArray, wrapped: PassphraseWrappedDek): BackupUnwrappedKeys {
    val masterDek = passphraseKeyWrapper.unwrapDek(passphrase, wrapped)
    try {
      val handle = VaultKeyHandle.fromMasterDek(masterDek)
      try {
        return BackupUnwrappedKeys(
          databaseKey = handle.copyDatabaseKeyBytes(),
          fileBlobKey = handle.copyFileBlobKeyBytes(),
        )
      } finally {
        handle.wipe()
      }
    } finally {
      Arrays.fill(masterDek, 0.toByte())
    }
  }
}
