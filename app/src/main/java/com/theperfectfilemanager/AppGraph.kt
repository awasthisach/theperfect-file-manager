package com.theperfectfilemanager

import android.content.Context
import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.data.db.EncryptedDatabaseFactory
import com.theperfect.core.data.db.EncryptedVaultSession
import com.theperfect.core.security.AndroidKeystoreKekProvider
import com.theperfect.core.security.FileLockoutStateStore
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultBlobCipher
import com.theperfect.core.security.VaultKeyManager
import com.theperfect.feature.vault.VaultDatabaseSessionOpener
import com.theperfect.feature.vault.VaultSessionController
import java.io.File

/**
 * Single manual composition root (OD-02, no Hilt).
 * Phase 1: Encrypted Room + SQLCipher session factory.
 * Phase 2: Auth-bound Keystore KEK, passphrase KDF, persisted lockout, AEAD blob cipher,
 * and domain-level VaultSessionController.
 */
class AppGraph(
  private val appContext: Context,
  private val encryptedDatabaseFactory: EncryptedDatabaseFactory = EncryptedDatabaseFactory(),
) {
  private val securityDir: File by lazy {
    File(appContext.noBackupFilesDir, "vault_security").apply { mkdirs() }
  }

  val vaultBlobCipher: VaultBlobCipher by lazy { VaultBlobCipher() }

  val vaultKeyManager: VaultKeyManager by lazy {
    VaultKeyManager(
      keystoreKekProvider = AndroidKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
      ),
    )
  }

  val vaultSessionController: VaultSessionController<EncryptedVaultSession> by lazy {
    VaultSessionController(
      keyManager = vaultKeyManager,
      sessionOpener = VaultDatabaseSessionOpener { keyMaterial ->
        openEncryptedVaultSession(keyMaterial)
      },
    )
  }

  fun openEncryptedVaultSession(keyMaterial: DatabaseKeyMaterial): EncryptedVaultSession =
    encryptedDatabaseFactory.openSession(appContext, keyMaterial)
}
