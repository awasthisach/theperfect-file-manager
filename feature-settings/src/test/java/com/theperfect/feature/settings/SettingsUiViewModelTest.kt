package com.theperfect.feature.settings

import com.theperfect.core.model.search.DeviceHealthProvider
import com.theperfect.core.model.search.DeviceIndexingConditions
import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingVectorRecord
import com.theperfect.core.model.search.ExcludedFolderRecord
import com.theperfect.core.model.search.FileInventoryEnumerator
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexCheckpointRecord
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.IndexPauseReason
import com.theperfect.core.model.search.IndexRunStatus
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.InventoryEnumerationResult
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.search.ResumableIndexController
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsUiViewModelTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class FakeFileInventoryStore : FileInventoryStore {
    val map = linkedMapOf<String, IndexedFileMetadata>()
    private val flow = MutableStateFlow<List<IndexedFileMetadata>>(emptyList())
    override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> = flow
    override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> = map.values.toList()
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

  private class FakeOcrTextStore : OcrTextStore {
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

  private class FakeEmbeddingIndexStore : EmbeddingIndexStore {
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

  private class FakeIndexControlStore : IndexControlStore {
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

  private fun newResumableController(
    inventoryStore: FakeFileInventoryStore,
    ocrStore: FakeOcrTextStore,
    embeddingStore: FakeEmbeddingIndexStore,
    controlStore: FakeIndexControlStore,
  ): ResumableIndexController = ResumableIndexController(
    enumerator = FileInventoryEnumerator { _, _ ->
      InventoryEnumerationResult(
        discoveredFiles = emptyList(),
        skippedFiles = emptyList(),
        mountedVolumeIds = emptySet(),
      )
    },
    fileInventoryStore = inventoryStore,
    ocrTextStore = ocrStore,
    embeddingIndexStore = embeddingStore,
    indexControlStore = controlStore,
    deviceHealthProvider = DeviceHealthProvider {
      DeviceIndexingConditions(batteryPercent = 90, isCharging = true, isThermalThrottled = false)
    },
  )

  @Test
  fun deleteEntireIndex_clearsIndexedFilesOcrEmbeddingsAndCheckpoint() = runTest {
    val prefsFile = File(tempFolder.newFolder("prefs_delete"), "app_settings.properties")
    val inventoryStore = FakeFileInventoryStore()
    val ocrStore = FakeOcrTextStore()
    val embeddingStore = FakeEmbeddingIndexStore()
    val controlStore = FakeIndexControlStore()

    val docPath = "/storage/emulated/0/Documents/receipt.pdf"
    inventoryStore.upsertFile(
      IndexedFileMetadata(
        canonicalPath = docPath,
        volumeId = "primary",
        displayName = "receipt.pdf",
        mimeType = "application/pdf",
        mediaType = IndexableMediaType.PDF,
        sizeBytes = 2048,
        lastModifiedEpochMs = 1_000L,
        indexedAtEpochMs = 2_000L,
      )
    )
    ocrStore.upsertOcrRecord(
      OcrTextRecord(
        canonicalPath = docPath,
        sourceSizeBytes = 2048,
        sourceLastModifiedEpochMs = 1_000L,
        status = OcrReadinessState.READY,
        extractedText = "Electricity bill March 2026",
        detectedScripts = setOf(OcrScript.LATIN),
        pagesProcessed = 1,
        pagesTotal = 1,
        updatedAtEpochMs = 2_000L,
      )
    )
    embeddingStore.replaceEmbeddingsForFile(
      canonicalPath = docPath,
      modality = EmbeddingModality.TEXT,
      records = listOf(
        EmbeddingVectorRecord(
          canonicalPath = docPath,
          chunkIndex = 0,
          modality = EmbeddingModality.TEXT,
          modelId = "test-model",
          vector = floatArrayOf(0.1f, 0.2f, 0.3f),
          sourceSizeBytes = 2048,
          sourceLastModifiedEpochMs = 1_000L,
          updatedAtEpochMs = 2_000L,
        )
      ),
    )
    controlStore.saveCheckpoint(
      IndexCheckpointRecord(
        status = IndexRunStatus.COMPLETED,
        pauseReason = IndexPauseReason.NONE,
        lastProcessedCanonicalPath = docPath,
        processedFilesCount = 1,
        totalFilesCount = 1,
        skippedFilesCount = 0,
        updatedAtEpochMs = 2_000L,
      )
    )

    val mutatedCalls = AtomicInteger(0)
    val vm = SettingsUiViewModel(
      preferenceStore = FileSettingsPreferenceStore(prefsFile),
      onApplyVaultIdleTimeoutMs = { false },
      indexController = newResumableController(inventoryStore, ocrStore, embeddingStore, controlStore),
      isIndexStoreWired = true,
      clockEpochMs = { 5_000L },
      onIndexMutated = { mutatedCalls.incrementAndGet() },
    )

    assertEquals(1, inventoryStore.getAllIndexedFiles().size)
    assertEquals(1, ocrStore.getAllOcrRecords().size)
    assertEquals(1, embeddingStore.getAllEmbeddings().size)

    vm.deleteEntireIndex()

    assertTrue("Indexed files store must be empty after deleteEntireIndex", inventoryStore.getAllIndexedFiles().isEmpty())
    assertTrue("OCR text store must be empty after deleteEntireIndex", ocrStore.getAllOcrRecords().isEmpty())
    assertTrue("Embeddings store must be empty after deleteEntireIndex", embeddingStore.getAllEmbeddings().isEmpty())
    assertNull("Checkpoint must be cleared after deleteEntireIndex", controlStore.getCheckpoint())
    assertEquals(1, mutatedCalls.get())
    assertEquals(SettingsStatusMessage.EntireIndexDeleted, vm.uiState.value.statusMessage)
    assertFalse(vm.uiState.value.isIndexBusy)
  }

  @Test
  fun folderExclusions_listAddAndRemove_purgesExcludedEntriesAndUpdatesState() = runTest {
    val prefsFile = File(tempFolder.newFolder("prefs_excl"), "app_settings.properties")
    val excludedDir = tempFolder.newFolder("private_scans")
    val excludedFile = File(excludedDir, "scan.pdf").canonicalPath

    val inventoryStore = FakeFileInventoryStore()
    val ocrStore = FakeOcrTextStore()
    val embeddingStore = FakeEmbeddingIndexStore()
    val controlStore = FakeIndexControlStore()

    inventoryStore.upsertFile(
      IndexedFileMetadata(
        canonicalPath = excludedFile,
        volumeId = "primary",
        displayName = "scan.pdf",
        mimeType = "application/pdf",
        mediaType = IndexableMediaType.PDF,
        sizeBytes = 512,
        lastModifiedEpochMs = 1_000L,
        indexedAtEpochMs = 2_000L,
      )
    )
    ocrStore.upsertOcrRecord(
      OcrTextRecord(
        canonicalPath = excludedFile,
        sourceSizeBytes = 512,
        sourceLastModifiedEpochMs = 1_000L,
        status = OcrReadinessState.READY,
        extractedText = "private scan text",
        detectedScripts = setOf(OcrScript.LATIN),
        pagesProcessed = 1,
        pagesTotal = 1,
        updatedAtEpochMs = 2_000L,
      )
    )

    val vm = SettingsUiViewModel(
      preferenceStore = FileSettingsPreferenceStore(prefsFile),
      onApplyVaultIdleTimeoutMs = { false },
      indexController = newResumableController(inventoryStore, ocrStore, embeddingStore, controlStore),
      isIndexStoreWired = true,
      clockEpochMs = { 9_000L },
    )

    vm.refreshExcludedFolders()
    assertTrue(vm.uiState.value.excludedFolders.isEmpty())

    vm.addExcludedFolder(excludedDir.path)
    assertEquals(listOf(excludedDir.canonicalPath), vm.uiState.value.excludedFolders)
    assertTrue(inventoryStore.getAllIndexedFiles().isEmpty())
    assertTrue(ocrStore.getAllOcrRecords().isEmpty())

    vm.removeExcludedFolder(excludedDir.canonicalPath)
    assertTrue(vm.uiState.value.excludedFolders.isEmpty())
  }

  @Test
  fun selectAutoLockTimeout_persistsValueAndAppliesToVaultCallback() = runTest {
    val prefsFile = File(tempFolder.newFolder("prefs_timeout"), "app_settings.properties")
    var appliedTimeoutMs: Long? = null
    val vm = SettingsUiViewModel(
      preferenceStore = FileSettingsPreferenceStore(prefsFile),
      onApplyVaultIdleTimeoutMs = { ms ->
        appliedTimeoutMs = ms
        true
      },
      indexController = null,
      isIndexStoreWired = false,
    )

    vm.selectAutoLockTimeout(VaultAutoLockTimeout.ONE_MINUTE)

    assertEquals(VaultAutoLockTimeout.ONE_MINUTE, vm.uiState.value.selectedAutoLockTimeout)
    assertEquals(60_000L, appliedTimeoutMs)
    assertEquals(
      SettingsStatusMessage.AutoLockUpdated(minutes = 1, lockedImmediately = true),
      vm.uiState.value.statusMessage,
    )
    assertEquals(VaultAutoLockTimeout.ONE_MINUTE, FileSettingsPreferenceStore(prefsFile).readAutoLockTimeout())
  }
}
