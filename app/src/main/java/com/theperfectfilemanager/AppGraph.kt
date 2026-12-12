package com.theperfectfilemanager

import android.content.Context
import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.data.db.EncryptedDatabaseFactory
import com.theperfect.core.data.db.EncryptedVaultSession
import com.theperfect.core.model.search.AllFilesAccessGate
import com.theperfect.core.model.search.AllFilesAccessStatus
import com.theperfect.core.model.search.DeviceHealthProvider
import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.FileInventoryEnumerator
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.search.StorageVolumeProvider
import com.theperfect.core.search.LocalFileSearchCoordinator
import com.theperfect.core.search.ResumableIndexController
import com.theperfect.core.security.AndroidKeystoreKekProvider
import com.theperfect.core.security.FileLockoutStateStore
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultBlobCipher
import com.theperfect.core.security.VaultKeyManager
import com.theperfect.core.storage.health.AndroidDeviceHealthProvider
import com.theperfect.core.storage.inventory.AndroidStorageVolumeProvider
import com.theperfect.core.storage.inventory.LocalFileInventoryEnumerator
import com.theperfect.core.storage.permission.AndroidAllFilesAccessGate
import com.theperfect.feature.search.SearchUiViewModel
import com.theperfect.feature.vault.VaultDatabaseSessionOpener
import com.theperfect.feature.vault.VaultSessionController
import com.theperfect.feature.vault.VaultUiViewModel
import java.io.File

/**
 * Complete set of the four local search index stores required to enable indexing and search.
 * In production these are exposed by [EncryptedVaultSession] (Room + SQLCipher).
 */
data class SearchIndexStores(
  val fileInventoryStore: FileInventoryStore,
  val ocrTextStore: OcrTextStore,
  val embeddingIndexStore: EmbeddingIndexStore,
  val indexControlStore: IndexControlStore,
)

fun EncryptedVaultSession.toSearchIndexStores(): SearchIndexStores = SearchIndexStores(
  fileInventoryStore = fileInventoryStore,
  ocrTextStore = ocrTextStore,
  embeddingIndexStore = embeddingIndexStore,
  indexControlStore = indexControlStore,
)

/**
 * Single manual composition root (OD-02, no Hilt).
 * Phase 1: Encrypted Room + SQLCipher session factory.
 * Phase 2: Auth-bound Keystore KEK, passphrase KDF, persisted lockout, AEAD blob cipher,
 * and domain-level VaultSessionController.
 * Item B1: Local search coordinator, resumable index controller, and SearchUiViewModel wiring
 * with fallback to [createUnwiredSearchViewModel] when any index store is unavailable.
 * Item B2: VaultUiViewModel wiring with VaultSessionController, VaultBlobCipher, and vault blob dir.
 */
class AppGraph(
  private val appContext: Context,
  private val encryptedDatabaseFactory: EncryptedDatabaseFactory = EncryptedDatabaseFactory(),
  private val allFilesAccessGate: AllFilesAccessGate = AndroidAllFilesAccessGate(),
  private val storageVolumeProvider: StorageVolumeProvider = AndroidStorageVolumeProvider(
    appContext = appContext,
    permissionGate = allFilesAccessGate,
  ),
  private val deviceHealthProvider: DeviceHealthProvider = AndroidDeviceHealthProvider(appContext),
  private val clockEpochMs: () -> Long = System::currentTimeMillis,
  private val basePolicyProvider: () -> IndexScanPolicy = { defaultSearchScanPolicy(appContext) },
) {
  private val securityDir: File by lazy {
    File(appContext.noBackupFilesDir, "vault_security").apply { mkdirs() }
  }

  val vaultBlobsDir: File by lazy {
    File(appContext.filesDir, "vault").apply { mkdirs() }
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

  val fileInventoryEnumerator: FileInventoryEnumerator by lazy {
    LocalFileInventoryEnumerator(volumeProvider = storageVolumeProvider)
  }

  fun openEncryptedVaultSession(keyMaterial: DatabaseKeyMaterial): EncryptedVaultSession =
    encryptedDatabaseFactory.openSession(appContext, keyMaterial)

  fun createVaultViewModel(): VaultUiViewModel<EncryptedVaultSession> = VaultUiViewModel(
    sessionController = vaultSessionController,
    catalogExtractor = { session -> session.catalogRepository },
    blobCipher = vaultBlobCipher,
    vaultBlobsDir = vaultBlobsDir,
    clockEpochMs = clockEpochMs,
  )

  fun createSearchViewModel(session: EncryptedVaultSession? = null): SearchUiViewModel =
    createSearchViewModel(session?.toSearchIndexStores())

  fun createSearchViewModel(stores: SearchIndexStores?): SearchUiViewModel =
    createSearchViewModel(
      fileInventoryStore = stores?.fileInventoryStore,
      ocrTextStore = stores?.ocrTextStore,
      embeddingIndexStore = stores?.embeddingIndexStore,
      indexControlStore = stores?.indexControlStore,
      enumerator = fileInventoryEnumerator,
      deviceHealthProvider = deviceHealthProvider,
      basePolicyProvider = basePolicyProvider,
      clockEpochMs = clockEpochMs,
      allFilesAccessGate = allFilesAccessGate,
    )
}

internal fun defaultSearchScanPolicy(appContext: Context): IndexScanPolicy = IndexScanPolicy(
  vaultRootPaths = buildSet {
    add(File(appContext.filesDir, "vault").absolutePath)
    add(File(appContext.noBackupFilesDir, "vault_security").absolutePath)
    appContext.getDatabasePath("the_perfect_vault.db").parentFile?.absolutePath?.let(::add)
  },
)

/**
 * Wires [SearchUiViewModel] and [ResumableIndexController] with real stores only when all four
 * index stores are present (`isIndexStoreWired = true`). Falls back to
 * [createUnwiredSearchViewModel] (`isIndexStoreWired = false`) whenever any store is missing.
 */
internal fun createSearchViewModel(
  fileInventoryStore: FileInventoryStore?,
  ocrTextStore: OcrTextStore?,
  embeddingIndexStore: EmbeddingIndexStore?,
  indexControlStore: IndexControlStore?,
  enumerator: FileInventoryEnumerator,
  deviceHealthProvider: DeviceHealthProvider,
  basePolicyProvider: () -> IndexScanPolicy,
  clockEpochMs: () -> Long = System::currentTimeMillis,
  allFilesAccessGate: AllFilesAccessGate = AllFilesAccessGate { AllFilesAccessStatus.GRANTED },
): SearchUiViewModel {
  if (
    fileInventoryStore == null ||
    ocrTextStore == null ||
    embeddingIndexStore == null ||
    indexControlStore == null
  ) {
    return createUnwiredSearchViewModel(allFilesAccessGate = allFilesAccessGate)
  }

  val coordinator = LocalFileSearchCoordinator(
    fileInventoryStore = fileInventoryStore,
    ocrTextStore = ocrTextStore,
    embeddingIndexStore = embeddingIndexStore,
  )
  val indexController = ResumableIndexController(
    enumerator = enumerator,
    fileInventoryStore = fileInventoryStore,
    ocrTextStore = ocrTextStore,
    embeddingIndexStore = embeddingIndexStore,
    indexControlStore = indexControlStore,
    deviceHealthProvider = deviceHealthProvider,
  )
  return SearchUiViewModel(
    searchCoordinator = coordinator,
    indexController = indexController,
    indexControlStore = indexControlStore,
    basePolicyProvider = basePolicyProvider,
    clockEpochMs = clockEpochMs,
    isIndexStoreWired = true,
    allFilesAccessGate = allFilesAccessGate,
  )
}
