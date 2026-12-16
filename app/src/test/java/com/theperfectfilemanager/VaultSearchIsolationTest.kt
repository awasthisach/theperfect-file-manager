package com.theperfectfilemanager

import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.model.VaultCatalogRepository
import com.theperfect.core.model.VaultFolder
import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.VaultTag
import com.theperfect.core.model.search.DeviceHealthProvider
import com.theperfect.core.model.search.DeviceIndexingConditions
import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingVectorRecord
import com.theperfect.core.model.search.ExcludedFolderRecord
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexCheckpointRecord
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.search.StorageVolumeDescriptor
import com.theperfect.core.model.search.StorageVolumeKind
import com.theperfect.core.model.search.StorageVolumeProvider
import com.theperfect.core.model.security.VaultLockedException
import com.theperfect.core.model.security.VaultState
import com.theperfect.core.model.security.VaultUnlockOutcome
import com.theperfect.core.security.AndroidKeystoreKekProvider
import com.theperfect.core.security.FileLockoutStateStore
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.KeystoreKekProvider
import com.theperfect.core.security.KeystoreWrappedDek
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultBlobCipher
import com.theperfect.core.security.VaultCryptoConstants
import com.theperfect.core.security.VaultKeyManager
import com.theperfect.core.storage.inventory.LocalFileInventoryEnumerator
import com.theperfect.feature.vault.VaultSessionController
import com.theperfect.feature.vault.VaultUiViewModel
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultSearchIsolationTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class InMemoryFileInventoryStore : FileInventoryStore {
    val map = linkedMapOf<String, IndexedFileMetadata>()
    var getAllCalls: Int = 0
    private val flow = MutableStateFlow<List<IndexedFileMetadata>>(emptyList())
    override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> = flow
    override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> {
      getAllCalls += 1
      return map.values.toList()
    }
    override suspend fun upsertFile(record: IndexedFileMetadata) {
      map[record.canonicalPath] = record
      flow.value = map.values.toList()
    }
    override suspend fun deleteByCanonicalPath(canonicalPath: String) {
      map.remove(canonicalPath)
      flow.value = map.values.toList()
    }
    override suspend fun deleteAll() {
      map.clear()
      flow.value = emptyList()
    }
  }

  private class InMemoryOcrTextStore : OcrTextStore {
    val map = linkedMapOf<String, OcrTextRecord>()
    private val flow = MutableStateFlow<List<OcrTextRecord>>(emptyList())
    override fun observeAllOcrRecords(): Flow<List<OcrTextRecord>> = flow
    override suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord? = map[canonicalPath]
    override suspend fun getAllOcrRecords(): List<OcrTextRecord> = map.values.toList()
    override suspend fun upsertOcrRecord(record: OcrTextRecord) {
      map[record.canonicalPath] = record
      flow.value = map.values.toList()
    }
    override suspend fun deleteByCanonicalPath(canonicalPath: String) {
      map.remove(canonicalPath)
      flow.value = map.values.toList()
    }
    override suspend fun deleteAll() {
      map.clear()
      flow.value = emptyList()
    }
  }

  private class InMemoryEmbeddingIndexStore : EmbeddingIndexStore {
    val rows = mutableListOf<EmbeddingVectorRecord>()
    private val countFlow = MutableStateFlow(0)
    override fun observeEmbeddingCount(): Flow<Int> = countFlow
    override suspend fun getEmbeddingsForFile(canonicalPath: String): List<EmbeddingVectorRecord> =
      rows.filter { it.canonicalPath == canonicalPath }
    override suspend fun getEmbeddingsByModality(modality: EmbeddingModality): List<EmbeddingVectorRecord> =
      rows.filter { it.modality == modality }
    override suspend fun getAllEmbeddings(): List<EmbeddingVectorRecord> = rows.toList()
    override suspend fun replaceEmbeddingsForFile(
      canonicalPath: String,
      modality: EmbeddingModality,
      records: List<EmbeddingVectorRecord>,
    ) {
      rows.removeAll { it.canonicalPath == canonicalPath && it.modality == modality }
      rows.addAll(records)
      countFlow.value = rows.size
    }
    override suspend fun deleteByCanonicalPath(canonicalPath: String) {
      rows.removeAll { it.canonicalPath == canonicalPath }
      countFlow.value = rows.size
    }
    override suspend fun deleteAll() {
      rows.clear()
      countFlow.value = 0
    }
  }

  private class InMemoryIndexControlStore : IndexControlStore {
    var checkpoint: IndexCheckpointRecord? = null
    val excluded = linkedMapOf<String, ExcludedFolderRecord>()
    private val cpFlow = MutableStateFlow<IndexCheckpointRecord?>(null)
    private val exFlow = MutableStateFlow<List<ExcludedFolderRecord>>(emptyList())
    override fun observeCheckpoint(): Flow<IndexCheckpointRecord?> = cpFlow
    override suspend fun getCheckpoint(): IndexCheckpointRecord? = checkpoint
    override suspend fun saveCheckpoint(record: IndexCheckpointRecord) {
      checkpoint = record
      cpFlow.value = record
    }
    override suspend fun clearCheckpoint() {
      checkpoint = null
      cpFlow.value = null
    }
    override fun observeExcludedFolders(): Flow<List<ExcludedFolderRecord>> = exFlow
    override suspend fun getExcludedFolders(): List<ExcludedFolderRecord> = excluded.values.toList()
    override suspend fun addExcludedFolder(record: ExcludedFolderRecord) {
      excluded[record.canonicalPath] = record
      exFlow.value = excluded.values.toList()
    }
    override suspend fun removeExcludedFolder(canonicalPath: String) {
      excluded.remove(canonicalPath)
      exFlow.value = excluded.values.toList()
    }
  }

  private class InMemoryVaultCatalogRepository : VaultCatalogRepository {
    private val folders = MutableStateFlow<Map<String, VaultFolder>>(emptyMap())
    private val items = MutableStateFlow<Map<String, VaultItemRecord>>(emptyMap())

    override fun observeFolders(): Flow<List<VaultFolder>> = folders.map { it.values.toList() }
    override fun observeItemsInFolder(folderId: String, includeTrashed: Boolean): Flow<List<VaultItemRecord>> =
      items.map { map -> map.values.filter { it.folderId == folderId && (includeTrashed || !it.isTrashed) } }
    override fun observeTagsForItem(itemId: String): Flow<List<VaultTag>> = MutableStateFlow(emptyList())
    override suspend fun upsertFolder(folder: VaultFolder) {
      folders.value = folders.value + (folder.id to folder)
    }
    override suspend fun upsertItem(item: VaultItemRecord) {
      items.value = items.value + (item.id to item)
    }
    override suspend fun markItemTrashed(itemId: String, trashedAtEpochMs: Long) = Unit
    override suspend fun upsertTag(tag: VaultTag) = Unit
    override suspend fun attachTagToItem(itemId: String, tagId: String) = Unit
    override suspend fun deleteFolder(folderId: String) {
      folders.value = folders.value - folderId
    }
    override suspend fun deleteItem(itemId: String) {
      items.value = items.value - itemId
    }
  }

  private class FakeVaultSession(
    val keyMaterial: DatabaseKeyMaterial,
    val catalog: VaultCatalogRepository,
  ) : Closeable {
    val inventoryStore = InMemoryFileInventoryStore()
    val indexStores = SearchIndexStores(
      fileInventoryStore = inventoryStore,
      ocrTextStore = InMemoryOcrTextStore(),
      embeddingIndexStore = InMemoryEmbeddingIndexStore(),
      indexControlStore = InMemoryIndexControlStore(),
    )
    var closed: Boolean = false
      private set

    override fun close() {
      closed = true
    }
  }

  private class FakeKeystoreKekProvider : KeystoreKekProvider {
    override val keyAlias: String = AndroidKeystoreKekProvider.DEFAULT_KEY_ALIAS
    override val requiresUserAuthentication: Boolean = true
    private var key: SecretKey? = null
    override fun hasKey(): Boolean = key != null
    override fun generateAuthBoundKey() {
      key = KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()
    }
    override fun deleteKey() {
      key = null
    }
    override fun createEncryptCipher(): Cipher {
      val iv = ByteArray(VaultCryptoConstants.GCM_IV_BYTES).also { SecureRandom().nextBytes(it) }
      return Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION).apply {
        init(Cipher.ENCRYPT_MODE, requireNotNull(key), GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv))
      }
    }
    override fun createDecryptCipher(iv: ByteArray): Cipher =
      Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION).apply {
        init(Cipher.DECRYPT_MODE, requireNotNull(key), GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv))
      }
    override fun wrapDek(authenticatedCipher: Cipher, dekBytes: ByteArray): KeystoreWrappedDek {
      authenticatedCipher.updateAAD(AndroidKeystoreKekProvider.KEYSTORE_WRAP_AAD)
      return KeystoreWrappedDek(keyAlias, authenticatedCipher.iv.copyOf(), authenticatedCipher.doFinal(dekBytes))
    }
    override fun unwrapDek(authenticatedCipher: Cipher, wrapped: KeystoreWrappedDek): ByteArray {
      authenticatedCipher.updateAAD(AndroidKeystoreKekProvider.KEYSTORE_WRAP_AAD)
      return authenticatedCipher.doFinal(wrapped.ciphertextWithTag)
    }
  }

  @Test
  fun vaultContentsAndEncryptedBlobs_neverAppearInSearchResults() = runBlocking {
    val root = tempFolder.newFolder("shared_root")
    val vaultBlobsDir = File(root, "vault").apply { mkdirs() }
    val securityDir = File(root, "vault_security").apply { mkdirs() }
    val databasesDir = File(root, "databases").apply { mkdirs() }
    File(databasesDir, "the_perfect_vault.db").writeBytes(byteArrayOf(0x01, 0x02, 0x03))
    val publicFile = File(root, "public_report_2026.txt").apply { writeText("Quarterly report") }

    val catalogRepo = InMemoryVaultCatalogRepository()
    val keyManager = VaultKeyManager(
      keystoreKekProvider = FakeKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(iterations = 10_000),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
        monotonicClock = { 10_000L },
      ),
    )
    val sessionController = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { FakeVaultSession(it, catalogRepo) },
      monotonicClock = { 10_000L },
    )
    val vaultVm = VaultUiViewModel(
      sessionController = sessionController,
      catalogExtractor = { it.catalog },
      blobCipher = VaultBlobCipher(),
      vaultBlobsDir = vaultBlobsDir,
      ioDispatcher = Dispatchers.IO,
      idGenerator = { "vault-secret-item-42" },
    )

    try {
      assertTrue(
        vaultVm.setupPassphrase(
          "emerald-peak-81-pass!".toCharArray(),
          "emerald-peak-81-pass!".toCharArray(),
        ),
      )
      val vaultRecord = vaultVm.addEncryptedNote(
        displayName = "secret_tax_return",
        plaintextContent = "confidential_ssn_999",
      )
      assertNotNull(vaultRecord)
      assertTrue(File(vaultBlobsDir, "vault-secret-item-42.tpvb").isFile)

      val inventoryStore = InMemoryFileInventoryStore()
      val ocrStore = InMemoryOcrTextStore()
      val embeddingStore = InMemoryEmbeddingIndexStore()
      val controlStore = InMemoryIndexControlStore()
      val enumerator = LocalFileInventoryEnumerator(
        volumeProvider = StorageVolumeProvider {
          listOf(
            StorageVolumeDescriptor(
              id = "primary",
              rootCanonicalPath = root.canonicalPath,
              kind = StorageVolumeKind.INTERNAL,
              isMounted = true,
            ),
          )
        },
      )
      val searchVm = createSearchViewModel(
        fileInventoryStore = inventoryStore,
        ocrTextStore = ocrStore,
        embeddingIndexStore = embeddingStore,
        indexControlStore = controlStore,
        enumerator = enumerator,
        deviceHealthProvider = DeviceHealthProvider {
          DeviceIndexingConditions(batteryPercent = 90, isCharging = true, isThermalThrottled = false)
        },
        basePolicyProvider = {
          IndexScanPolicy(
            vaultRootPaths = setOf(
              vaultBlobsDir.canonicalPath,
              securityDir.canonicalPath,
              databasesDir.canonicalPath,
            ),
          )
        },
      )

      searchVm.startOrResumeIndexing()
      assertEquals(1, searchVm.uiState.value.indexedFileCount)
      assertEquals(listOf(publicFile.canonicalPath), inventoryStore.map.keys.toList())

      val forbiddenQueries = listOf(
        "secret_tax_return",
        "vault-secret-item-42",
        "tpvb",
        "confidential",
        "key_envelopes",
        "lockout_state",
        "the_perfect_vault",
        "vault",
      )
      for (query in forbiddenQueries) {
        searchVm.onQueryChanged(query)
        searchVm.submitSearch()
        assertTrue(
          "Vault content query '$query' must return zero search results",
          searchVm.uiState.value.results.isEmpty(),
        )
      }

      searchVm.onQueryChanged("public_report")
      searchVm.submitSearch()
      assertEquals(1, searchVm.uiState.value.results.size)
      assertEquals(publicFile.canonicalPath, searchVm.uiState.value.results.single().canonicalPath)
    } finally {
      vaultVm.close()
    }
  }

  @Test
  fun sessionBoundStores_rejectStaleReferencesAfterLockAndUnlock() = runBlocking {
    val securityDir = tempFolder.newFolder("session_bound_security")
    val keyManager = VaultKeyManager(
      keystoreKekProvider = FakeKeystoreKekProvider(),
      passphraseKeyWrapper = PassphraseKeyWrapper(iterations = 10_000),
      envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(securityDir, "lockout_state.properties")),
      ),
    )
    val sessions = mutableListOf<FakeVaultSession>()
    val sessionController = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { keyMaterial ->
        FakeVaultSession(keyMaterial, InMemoryVaultCatalogRepository()).also(sessions::add)
      },
      monotonicClock = { 10_000L },
    )
    val passphrase = "session-bound-test-passphrase".toCharArray()

    try {
      sessionController.initializeWithPassphraseOnly(passphrase.copyOf(), nowElapsedMs = 10_000L)
      val firstSession = sessions.single()
      val staleStores = sessionBoundIndexStores(sessionController, firstSession) { it.indexStores }

      assertTrue(staleStores.fileInventoryStore.getAllIndexedFiles().isEmpty())
      assertEquals(1, firstSession.inventoryStore.getAllCalls)

      sessionController.lock(nowElapsedMs = 10_001L)
      assertTrue(firstSession.closed)
      assertVaultLocked { staleStores.fileInventoryStore.getAllIndexedFiles() }
      assertVaultLocked { staleStores.ocrTextStore.getAllOcrRecords() }
      assertVaultLocked { staleStores.embeddingIndexStore.getAllEmbeddings() }
      assertVaultLocked { staleStores.indexControlStore.getCheckpoint() }
      assertEquals(1, firstSession.inventoryStore.getAllCalls)

      val unlockOutcome = sessionController.unlockWithPassphrase(passphrase.copyOf(), nowElapsedMs = 10_000L)
      assertTrue(
        "Expected test Vault unlock to succeed: $unlockOutcome",
        unlockOutcome is VaultUnlockOutcome.Success,
      )
      assertVaultLocked { staleStores.fileInventoryStore.getAllIndexedFiles() }
      assertVaultLocked { staleStores.ocrTextStore.getAllOcrRecords() }
      assertVaultLocked { staleStores.embeddingIndexStore.getAllEmbeddings() }
      assertVaultLocked { staleStores.indexControlStore.getCheckpoint() }
      assertEquals(1, firstSession.inventoryStore.getAllCalls)

      assertEquals(2, sessions.size)
      val replacementSession = sessions.last()
      val activeStores = sessionBoundIndexStores(sessionController, replacementSession) { it.indexStores }
      assertTrue(activeStores.fileInventoryStore.getAllIndexedFiles().isEmpty())
      assertEquals(1, replacementSession.inventoryStore.getAllCalls)

      val observationStarted = CompletableDeferred<Unit>()
      val observation = launch(Dispatchers.IO) {
        activeStores.fileInventoryStore.observeIndexedFiles().collect {
          observationStarted.complete(Unit)
        }
      }
      observationStarted.await()
      val lock = async(Dispatchers.Default) { sessionController.lock(nowElapsedMs = 10_003L) }
      assertTrue(withTimeout(5_000L) { lock.await() } is VaultState.Locked)
      observation.join()
    } finally {
      sessionController.close()
      passphrase.fill('\u0000')
    }
  }

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }

  private suspend fun assertVaultLocked(operation: suspend () -> Unit) {
    try {
      operation()
      fail("A stale index store must reject access.")
    } catch (_: VaultLockedException) {
    }
  }

  @Test
  fun staticCheck_vaultUiReplacesPlaceholderAndHasNoLoggingOrNetworkCalls() {
    val root = repoRoot()
    val appShell = File(root, "app/src/main/java/com/theperfectfilemanager/AppShell.kt").readText()
    assertFalse("Placeholder testTag must be removed from AppShell.kt", appShell.contains("vault_placeholder_screen"))
    assertFalse("VaultPlaceholderDestination must be removed from AppShell.kt", appShell.contains("VaultPlaceholderDestination"))
    assertTrue("AppShell.kt must retain FLAG_SECURE on Vault destination", appShell.contains("FLAG_SECURE"))

    val vaultFiles = listOf(
      File(root, "app/src/main/java/com/theperfectfilemanager/VaultScreen.kt"),
      File(root, "feature-vault/src/main/java/com/theperfect/feature/vault/VaultUiViewModel.kt"),
    )
    val forbiddenTokens = listOf(
      "android.util.Log",
      "println(",
      "java.net.",
      "javax.net.",
      "okhttp3",
      "retrofit2",
      "io.ktor",
      "HttpURLConnection",
      "android.net.ConnectivityManager",
    )
    for (file in vaultFiles) {
      assertTrue("${file.name} must exist", file.isFile)
      val source = file.readText()
      for (token in forbiddenTokens) {
        assertFalse(
          "Forbidden token '$token' found in ${file.path}",
          source.contains(token),
        )
      }
    }
  }
}
