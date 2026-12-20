package com.theperfect.core.security

import java.util.Arrays

/**
 * Backup archive के passphrase envelope से DB key निकालता है। यह live Keystore या live
 * envelope store को नहीं छूता। Master DEK और handle काम के बाद मिटाए जाते हैं।
 */
class VaultBackupKeyUnwrapper(
  private val passphraseKeyWrapper: PassphraseKeyWrapper = PassphraseKeyWrapper(),
) {
  /** लौटाई गई DB key की ज़िम्मेदारी caller की है; इस्तेमाल के बाद उसे मिटाना होगा। */
  fun unwrapDatabaseKey(passphrase: CharArray, wrapped: PassphraseWrappedDek): ByteArray {
    val masterDek = passphraseKeyWrapper.unwrapDek(passphrase, wrapped)
    try {
      val handle = VaultKeyHandle.fromMasterDek(masterDek)
      try {
        return handle.copyDatabaseKeyBytes()
      } finally {
        handle.wipe()
      }
    } finally {
      Arrays.fill(masterDek, 0.toByte())
    }
  }
}
