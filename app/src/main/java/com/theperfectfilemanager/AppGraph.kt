package com.theperfectfilemanager

import android.content.Context
import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.data.db.EncryptedDatabaseFactory
import com.theperfect.core.data.db.EncryptedVaultSession
import com.theperfect.core.data.db.SqlCipherSnapshotProbe
import com.theperfect.core.data.db.ThePerfectDatabase
import com.theperfect.core.model.search.AllFilesAccessGate
import com.theperfect.core.model.search.AllFilesAccessStatus
import com.theperfect.core.model.search.DeviceHealthProvider
import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.FileInventoryEnumerator
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.search.StorageVolumeProvider
import com.theperfect.core.search.LocalFileSearchCoordinator
import com.theperfect.core.search.ResumableIndexController
import com.theperfect.core.model.browser.DirectDirectoryBrowser
import com.theperfect.core.model.browser.SafTreeBrowser
import com.theperfect.core.model.browser.SafTreeGrantStore
import com.theperfect.core.ocr.AndroidOcrPageDecoder
import com.theperfect.core.ocr.MlKitBundledTextRecognizer
import com.theperfect.core.ocr.OnDeviceOcrProcessor
import com.theperfect.core.security.AndroidKeystoreKekProvider
import com.theperfect.core.security.FileLockoutStateStore
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultBlobCipher
import com.theperfect.core.security.VaultKeyManager
import com.theperfect.core.storage.browser.AndroidSafTreeBrowser
import com.theperfect.core.storage.browser.FileSafTreeGrantStore
import com.theperfect.core.storage.browser.LocalDirectDirectoryBrowser
import com.theperfect.core.storage.health.AndroidDeviceHealthProvider
import com.theperfect.core.storage.inventory.AndroidStorageVolumeProvider
import com.theperfect.core.storage.inventory.LocalFileInventoryEnumerator
import com.theperfect.core.storage.permission.AndroidAllFilesAccessGate
import com.theperfect.feature.browser.BrowserUiViewModel
import com.theperfect.feature.search.SearchUiViewModel
import com.theperfect.feature.settings.FileSettingsPreferenceStore
import com.theperfect.feature.settings.SettingsPreferenceStore
import com.theperfect.feature.settings.SettingsUiViewModel
import com.theperfect.feature.vault.VaultDatabaseSessionOpener
import com.theperfect.feature.vault.VaultRestoreService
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
 * Item B3: File Browser wiring with AllFilesAccessGate (API 30+ MANAGE vs API 26-29 SAF fallback).
 * Item B4: App-private SettingsPreferenceStore, Vault auto-lock timeout sync, and SettingsUiViewModel wiring.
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
  private val customSettingsPreferenceStore: SettingsPreferenceStore? = null,
  private val customDirectDirectoryBrowser: DirectDirectoryBrowser? = null,
  private val customSafTreeBrowser: SafTreeBrowser? = null,
  private val customSafTreeGrantStore: SafTreeGrantStore? = null,
) {
  private val securityDir: File by lazy {
    File(appContext.noBackupFilesDir, "vault_security").apply { mkdirs() }
  }

  private val browserDir: File by lazy {
    File(appContext.noBackupFilesDir, "browser").apply { mkdirs() }
  }

  val directDirectoryBrowser: DirectDirectoryBrowser by lazy {
    customDirectDirectoryBrowser ?: LocalDirectDirectoryBrowser()
  }

  val safTreeBrowser: SafTreeBrowser by lazy {
    customSafTreeBrowser ?: AndroidSafTreeBrowser(appContext)
  }

  val safTreeGrantStore: SafTreeGrantStore by lazy {
    customSafTreeGrantStore ?: FileSafTreeGrantStore(File(browserDir, "saf_grants.properties"))
  }

  private val settingsDir: File by lazy {
    File(appContext.noBackupFilesDir, "settings").apply { mkdirs() }
  }

  val settingsPreferenceStore: SettingsPreferenceStore by lazy {
    customSettingsPreferenceStore
      ?: FileSettingsPreferenceStore(File(settingsDir, "app_settings.properties"))
  }

  val vaultBlobsDir: File by lazy {
    File(appContext.filesDir, "vault").apply { mkdirs() }
  }

  val vaultBackupService: com.theperfect.feature.vault.VaultBackupService by lazy {
    com.theperfect.feature.vault.VaultBackupService(
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      vaultBlobsDir = vaultBlobsDir,
      stagingDir = File(appContext.cacheDir, "vault_backup_staging"),
      writeSnapshot = { target ->
        vaultSessionController.withUnlockedSession { session ->
          vaultSessionController.withDatabaseKeyCopy { key ->
            session.exportEncryptedSnapshot(target, key)
          }
        }
      },
    )
  }

  internal val vaultBackupExportCoordinator: VaultBackupExportCoordinator by lazy {
    VaultBackupExportCoordinator(
      pendingDir = File(appContext.cacheDir, "vault_backup_pending"),
      exportToStream = { output -> vaultBackupService.exportTo(output) },
    )
  }
  val vaultBlobCipher: VaultBlobCipher by lazy { VaultBlobCipher() }

  internal val vaultWipeCoordinator: VaultWipeCoordinator by lazy {
    VaultWipeCoordinator(
      wipeIntentFile = File(securityDir, "wipe_intent.properties"),
      databaseFile = appContext.getDatabasePath(ThePerfectDatabase.DATABASE_NAME),
      blobsDir = vaultBlobsDir,
      securityDir = securityDir,
      backupStagingDir = File(appContext.cacheDir, "vault_backup_staging"),
      backupPendingDir = File(appContext.cacheDir, "vault_backup_pending"),
      restoreStagingDir = File(appContext.cacheDir, "vault_restore_staging"),
      restoreJournalFile = File(securityDir, "restore_journal.properties"),
      envelopeFile = File(securityDir, "key_envelopes.properties"),
      lockoutFile = File(securityDir, "lockout_state.properties"),
      withSessionGate = { action -> vaultSessionController.withDestructiveWipeGate(action) },
      withRestoreLock = { action -> vaultRestoreService.withExclusiveMaintenance(action) },
      quiesceBackupExport = { vaultBackupExportCoordinator.quiesceAndDiscard() },
      resumeBackupExport = { vaultBackupExportCoordinator.resumeAfterWipe() },
      resetVaultKeys = { vaultKeyManager.resetVaultKeys() },
    )
  }

  internal fun wipeVault(): VaultWipeCoordinator.Result = vaultWipeCoordinator.wipe()


  private val vaultLockoutController: PersistedVaultLockoutController by lazy {
    PersistedVaultLockoutController(
      store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
    )
  }

  val vaultRestoreService: VaultRestoreService by lazy {
    VaultRestoreService(
      liveDbFile = appContext.getDatabasePath(ThePerfectDatabase.DATABASE_NAME),
      liveBlobsDir = vaultBlobsDir,
      liveEnvelopeFile = File(securityDir, "key_envelopes.properties"),
      stagingDir = File(appContext.cacheDir, "vault_restore_staging"),
      lockoutController = vaultLockoutController,
      snapshotPasses = { file, key -> SqlCipherSnapshotProbe.passes(appContext, file, key) },
      snapshotInspector = { file, key -> SqlCipherSnapshotProbe.inspect(appContext, file, key) },
      journalFile = File(securityDir, "restore_journal.properties"),
      closeVaultSession = { vaultSessionController.lock() },
      onRestoreStateChanged = { vaultSessionController.refreshState() },
      onRecoveryRequired = { vaultSessionController.markRestoreRecoveryRequired() },
    )
  }

  val vaultKeyManager: VaultKeyManager by lazy {
    VaultKeyManager(
      keystoreKekProvider = AndroidKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = vaultLockoutController,
    )
  }

  val vaultSessionController: VaultSessionController<EncryptedVaultSession> by lazy {
    // A pending wipe has priority over restore recovery: do not restore old rollback copies
    // after a destructive wipe intent has been durably recorded.
    val wipeRecovery = vaultWipeCoordinator.recoverPendingWipeIfNeeded()
    val restoreRecoveryRequired = when (wipeRecovery) {
      is VaultWipeCoordinator.Result.Failed -> true
      else -> vaultRestoreService.recoverPendingRestoreIfNeeded(notifyStateChanged = false) is
        com.theperfect.feature.vault.VaultRestoreJournal.RecoveryResult.RecoveryRequired
    }
    VaultSessionController(
      keyManager = vaultKeyManager,
      sessionOpener = VaultDatabaseSessionOpener { keyMaterial ->
        openEncryptedVaultSession(keyMaterial)
      },
      idleTimeoutMs = settingsPreferenceStore.readAutoLockTimeout().toMillis(),
      startupRecoveryRequired = restoreRecoveryRequired,
    )
  }

  val fileInventoryEnumerator: FileInventoryEnumerator by lazy {
    LocalFileInventoryEnumerator(volumeProvider = storageVolumeProvider)
  }

  private val ocrLatinRecognizer: MlKitBundledTextRecognizer by lazy {
    MlKitBundledTextRecognizer.latin()
  }

  private val ocrDevanagariRecognizer: MlKitBundledTextRecognizer by lazy {
    MlKitBundledTextRecognizer.devanagari()
  }

  private val ocrPageDecoder: AndroidOcrPageDecoder by lazy { AndroidOcrPageDecoder() }

  /**
   * Builds the OCR hook for one vault session. Recognizers are app-lifetime and shared,
   * so the processor is never closed here.
   */
  private fun ocrIndexHook(ocrTextStore: OcrTextStore): suspend (IndexedFileMetadata) -> Unit {
    val processor = OnDeviceOcrProcessor(
      latinRecognizer = ocrLatinRecognizer,
      devanagariRecognizer = ocrDevanagariRecognizer,
      pageDecoder = ocrPageDecoder,
      ocrTextStore = ocrTextStore,
    )
    return { file -> processor.processFile(file, basePolicyProvider(), clockEpochMs()) }
  }

  fun openEncryptedVaultSession(keyMaterial: DatabaseKeyMaterial): EncryptedVaultSession =
    encryptedDatabaseFactory.openSession(appContext, keyMaterial)

  /**
   * Creates the File Browser with the same permission gate and storage-volume provider used by
   * local indexing. App-private Vault, security, and database roots are excluded from direct browsing.
   */
  fun createBrowserViewModel(): BrowserUiViewModel = BrowserUiViewModel(
    allFilesAccessGate = allFilesAccessGate,
    storageVolumeProvider = storageVolumeProvider,
    directDirectoryBrowser = directDirectoryBrowser,
    safTreeBrowser = safTreeBrowser,
    safTreeGrantStore = safTreeGrantStore,
    excludedVaultRootPathsProvider = {
      buildSet {
        add(vaultBlobsDir.canonicalPath)
        add(securityDir.canonicalPath)
        appContext.getDatabasePath("the_perfect_vault.db").parentFile
          ?.canonicalPath
          ?.let(::add)
      }
    },
    clockEpochMs = clockEpochMs,
  )

  fun createVaultViewModel(): VaultUiViewModel<EncryptedVaultSession> = VaultUiViewModel(
    sessionController = vaultSessionController,
    catalogExtractor = { session -> session.catalogRepository },
    blobCipher = vaultBlobCipher,
    vaultBlobsDir = vaultBlobsDir,
    clockEpochMs = clockEpochMs,
  )

  fun createSearchViewModel(session: EncryptedVaultSession? = null): SearchUiViewModel =
    createSearchViewModel(session?.let(::sessionBoundIndexStores))

  private fun sessionBoundIndexStores(session: EncryptedVaultSession): SearchIndexStores =
    sessionBoundIndexStores(
      controller = vaultSessionController,
      expectedSession = session,
      storesForSession = EncryptedVaultSession::toSearchIndexStores,
    )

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
      onFileIndexed = stores?.let { ocrIndexHook(it.ocrTextStore) } ?: NoOpIndexHook,
    )

  fun createSettingsViewModel(
    session: EncryptedVaultSession? = null,
    onIndexMutated: suspend () -> Unit = {},
    sharedIndexController: ResumableIndexController? = null,
  ): SettingsUiViewModel = createSettingsViewModel(
    stores = session?.let(::sessionBoundIndexStores),
    onIndexMutated = onIndexMutated,
    sharedIndexController = sharedIndexController,
  )

  fun createSettingsViewModel(
    stores: SearchIndexStores?,
    onIndexMutated: suspend () -> Unit = {},
    sharedIndexController: ResumableIndexController? = null,
  ): SettingsUiViewModel = createSettingsViewModel(
    preferenceStore = settingsPreferenceStore,
    onApplyVaultIdleTimeoutMs = { newTimeoutMs ->
      vaultSessionController.updateIdleTimeoutMs(newTimeoutMs)
    },
    fileInventoryStore = stores?.fileInventoryStore,
    ocrTextStore = stores?.ocrTextStore,
    embeddingIndexStore = stores?.embeddingIndexStore,
    indexControlStore = stores?.indexControlStore,
    enumerator = fileInventoryEnumerator,
    deviceHealthProvider = deviceHealthProvider,
    clockEpochMs = clockEpochMs,
    onFileIndexed = stores?.let { ocrIndexHook(it.ocrTextStore) } ?: NoOpIndexHook,
    onIndexMutated = onIndexMutated,
    sharedIndexController = sharedIndexController,
  )
}

internal val NoOpIndexHook: suspend (IndexedFileMetadata) -> Unit = {}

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
  onFileIndexed: suspend (IndexedFileMetadata) -> Unit = NoOpIndexHook,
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
    onFileIndexed = onFileIndexed,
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

internal fun createSettingsViewModel(
  preferenceStore: SettingsPreferenceStore,
  onApplyVaultIdleTimeoutMs: (Long) -> Boolean,
  fileInventoryStore: FileInventoryStore?,
  ocrTextStore: OcrTextStore?,
  embeddingIndexStore: EmbeddingIndexStore?,
  indexControlStore: IndexControlStore?,
  enumerator: FileInventoryEnumerator,
  deviceHealthProvider: DeviceHealthProvider,
  clockEpochMs: () -> Long = System::currentTimeMillis,
  onFileIndexed: suspend (IndexedFileMetadata) -> Unit = NoOpIndexHook,
  onIndexMutated: suspend () -> Unit = {},
  sharedIndexController: ResumableIndexController? = null,
): SettingsUiViewModel {
  val allStoresPresent =
    fileInventoryStore != null &&
      ocrTextStore != null &&
      embeddingIndexStore != null &&
      indexControlStore != null

  val indexController = sharedIndexController ?: if (allStoresPresent) {
    ResumableIndexController(
      enumerator = enumerator,
      fileInventoryStore = fileInventoryStore,
      ocrTextStore = ocrTextStore,
      embeddingIndexStore = embeddingIndexStore,
      indexControlStore = indexControlStore,
      deviceHealthProvider = deviceHealthProvider,
      onFileIndexed = onFileIndexed,
    )
  } else {
    null
  }

  return SettingsUiViewModel(
    preferenceStore = preferenceStore,
    onApplyVaultIdleTimeoutMs = onApplyVaultIdleTimeoutMs,
    indexController = indexController,
    isIndexStoreWired = allStoresPresent,
    clockEpochMs = clockEpochMs,
    onIndexMutated = onIndexMutated,
  )
}
