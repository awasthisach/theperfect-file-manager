package com.theperfectfilemanager

import android.content.Context
import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.data.db.EncryptedDatabaseFactory
import com.theperfect.core.data.db.EncryptedVaultSession

/**
 * Single manual composition root (OD-02, no Hilt).
 * Phase 1 wires only the encrypted database session factory.
 * Vault key provisioning (Phase 2), storage (Phase 3), backup (Phase 4), OCR/search (Phase 5),
 * and Google Drive (Phase 6) will be wired here in their respective phases.
 */
class AppGraph(
  private val appContext: Context,
  private val encryptedDatabaseFactory: EncryptedDatabaseFactory = EncryptedDatabaseFactory(),
) {
  fun openEncryptedVaultSession(keyMaterial: DatabaseKeyMaterial): EncryptedVaultSession =
    encryptedDatabaseFactory.openSession(appContext, keyMaterial)
}
