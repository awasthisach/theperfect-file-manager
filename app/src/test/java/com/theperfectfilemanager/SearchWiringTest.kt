package com.theperfectfilemanager

import com.theperfect.core.model.search.DeviceHealthProvider
import com.theperfect.core.model.search.DeviceIndexingConditions
import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingModelReadiness
import com.theperfect.core.model.search.EmbeddingVectorRecord
import com.theperfect.core.model.search.ExcludedFolderRecord
import com.theperfect.core.model.search.FileInventoryEnumerator
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexCheckpointRecord
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.IndexPauseReason
import com.theperfect.core.model.search.IndexRunStatus
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.search.SearchMatchType
import com.theperfect.core.model.search.SearchReadinessState
import com.theperfect.core.model.search.StorageVolumeDescriptor
import com.theperfect.core.model.search.StorageVolumeKind
import com.theperfect.core.model.search.StorageVolumeProvider
import com.theperfect.core.storage.inventory.LocalFileInventoryEnumerator
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SearchWiringTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class InMemoryFileInventoryStore : FileInventoryStore {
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

  private val healthyDevice = DeviceHealthProvider {
    DeviceIndexingConditions(batteryPercent = 95, isCharging = true, isThermalThrottled = false)
  }

  @Test
  fun wiredSearchViewModel_startOrResumeIndexing_runsAndReturnsIndexedSearchResults() = runBlocking {
    val storageRoot = tempFolder.newFolder("storage_primary")
    val vaultRoot = tempFolder.newFolder("vault_root")
    val invoiceFile = File(storageRoot, "invoice_2026.txt").apply { writeText("tax invoice") }
    File(storageRoot, "notes.pdf").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
    File(vaultRoot, "vault_invoice.txt").apply { writeText("secret") }

    val inventoryStore = InMemoryFileInventoryStore()
    val ocrStore = InMemoryOcrTextStore()
    val embeddingStore = InMemoryEmbeddingIndexStore()
    val controlStore = InMemoryIndexControlStore()

    val enumerateCalls = AtomicInteger(0)
    val realEnumerator = LocalFileInventoryEnumerator(
      volumeProvider = StorageVolumeProvider {
        listOf(
          StorageVolumeDescriptor(
            id = "primary",
            rootCanonicalPath = storageRoot.canonicalPath,
            kind = StorageVolumeKind.INTERNAL,
            isMounted = true,
          )
        )
      },
    )
    val countingEnumerator = FileInventoryEnumerator { policy, nowEpochMs ->
      enumerateCalls.incrementAndGet()
      realEnumerator.enumerate(policy, nowEpochMs)
    }

    val viewModel = createSearchViewModel(
      fileInventoryStore = inventoryStore,
      ocrTextStore = ocrStore,
      embeddingIndexStore = embeddingStore,
      indexControlStore = controlStore,
      enumerator = countingEnumerator,
      deviceHealthProvider = healthyDevice,
      basePolicyProvider = { IndexScanPolicy(vaultRootPaths = setOf(vaultRoot.canonicalPath)) },
      clockEpochMs = { 42_000L },
    )

    val initialState = viewModel.uiState.value
    assertTrue("All four stores present must set isIndexStoreWired = true", initialState.isIndexStoreWired)
    assertTrue("Start/Resume must be enabled when wired", initialState.isStartOrResumeEnabled)
    assertEquals(EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP, initialState.modelReadiness)
    assertFalse("Semantic mode must stay disabled without verified model", initialState.isSemanticSearchEnabled)

    viewModel.startOrResumeIndexing()

    assertEquals("Wired VM must not early-return; enumerator must run once", 1, enumerateCalls.get())
    val afterIndex = viewModel.uiState.value
    assertEquals(IndexRunStatus.COMPLETED, afterIndex.indexRunStatus)
    assertEquals(2, afterIndex.indexedFileCount)
    assertEquals(SearchReadinessState.READY, afterIndex.readinessState)

    viewModel.onQueryChanged("invoice")
    viewModel.submitSearch()

    val afterSearch = viewModel.uiState.value
    assertTrue(afterSearch.hasSearched)
    assertEquals(1, afterSearch.results.size)
    assertEquals(invoiceFile.canonicalPath, afterSearch.results.first().canonicalPath)
    assertEquals(SearchMatchType.FILENAME, afterSearch.results.first().matchType)
  }

  @Test
  fun partialStores_fallBackToUnwiredViewModel_andEarlyReturnOnStartOrResume() = runBlocking {
    val inventoryStore = InMemoryFileInventoryStore()
    val ocrStore = InMemoryOcrTextStore()
    val embeddingStore = InMemoryEmbeddingIndexStore()
    val controlStore = InMemoryIndexControlStore()
    val enumerateCalls = AtomicInteger(0)
    val enumerator = FileInventoryEnumerator { _, _ ->
      enumerateCalls.incrementAndGet()
      error("Enumerator must never execute when any store is missing")
    }
    val policyProvider = { IndexScanPolicy(vaultRootPaths = emptySet()) }

    val partialCandidates = listOf(
      createSearchViewModel(
        fileInventoryStore = null,
        ocrTextStore = ocrStore,
        embeddingIndexStore = embeddingStore,
        indexControlStore = controlStore,
        enumerator = enumerator,
        deviceHealthProvider = healthyDevice,
        basePolicyProvider = policyProvider,
      ),
      createSearchViewModel(
        fileInventoryStore = inventoryStore,
        ocrTextStore = null,
        embeddingIndexStore = embeddingStore,
        indexControlStore = controlStore,
        enumerator = enumerator,
        deviceHealthProvider = healthyDevice,
        basePolicyProvider = policyProvider,
      ),
      createSearchViewModel(
        fileInventoryStore = inventoryStore,
        ocrTextStore = ocrStore,
        embeddingIndexStore = null,
        indexControlStore = controlStore,
        enumerator = enumerator,
        deviceHealthProvider = healthyDevice,
        basePolicyProvider = policyProvider,
      ),
      createSearchViewModel(
        fileInventoryStore = inventoryStore,
        ocrTextStore = ocrStore,
        embeddingIndexStore = embeddingStore,
        indexControlStore = null,
        enumerator = enumerator,
        deviceHealthProvider = healthyDevice,
        basePolicyProvider = policyProvider,
      ),
    )

    for (vm in partialCandidates) {
      assertFalse("Missing store must keep isIndexStoreWired = false", vm.uiState.value.isIndexStoreWired)
      assertFalse(vm.uiState.value.isStartOrResumeEnabled)
      vm.startOrResumeIndexing()
      assertEquals(IndexRunStatus.IDLE, vm.uiState.value.indexRunStatus)
    }
    assertEquals(0, enumerateCalls.get())
  }

  @Test
  fun unwiredSearchViewModel_stillEarlyReturnsOnStartOrResumeAndPause() = runBlocking {
    val viewModel = createUnwiredSearchViewModel()
    assertFalse(viewModel.uiState.value.isIndexStoreWired)
    assertFalse(viewModel.uiState.value.isStartOrResumeEnabled)
    assertFalse(viewModel.uiState.value.isPauseEnabled)

    viewModel.startOrResumeIndexing()
    assertEquals(IndexRunStatus.IDLE, viewModel.uiState.value.indexRunStatus)
    assertEquals(0, viewModel.uiState.value.indexedFileCount)

    viewModel.requestPauseIndexing()
    assertEquals(IndexRunStatus.IDLE, viewModel.uiState.value.indexRunStatus)
    assertEquals(IndexPauseReason.NONE, viewModel.uiState.value.pauseReason)
  }
}
