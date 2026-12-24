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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Deterministic tests for B3 / SET-001:
 * - CancellationException propagation across all 4 SettingsUiViewModel index methods.
 * - UI busy-state recovery (isIndexBusy = false) via finally on cancellation and normal errors.
 * - Retry-safe, idempotent cleanup (never atomic): partial state after cancellation never claims
 *   success, and retrying completes full cleanup.
 */
class SettingsUiViewModelCancellationTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class StubInventoryStore : FileInventoryStore {
    val map = linkedMapOf<String, IndexedFileMetadata>()
    var onDeleteByPath: ((String) -> Unit)? = null
    var onDeleteAll: (() -> Unit)? = null
    private val flow = MutableStateFlow<List<IndexedFileMetadata>>(emptyList())
    override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> = flow
    override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> = map.values.toList()
    override suspend fun upsertFile(record: IndexedFileMetadata) {
      map[record.canonicalPath] = record
      flow.value = map.values.toList()
    }
    override suspend fun deleteByCanonicalPath(canonicalPath: String) {
      onDeleteByPath?.invoke(canonicalPath)
      map.remove(canonicalPath)
      flow.value = map.values.toList()
    }
    override suspend fun deleteAll() {
      onDeleteAll?.invoke()
      map.clear()
      flow.value = emptyList()
    }
  }

  private class StubOcrStore : OcrTextStore {
    val map = linkedMapOf<String, OcrTextRecord>()
    var onDeleteAll: (() -> Unit)? = null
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
      onDeleteAll?.invoke()
      map.clear()
      flow.value = emptyList()
    }
  }

  private class StubEmbeddingStore : EmbeddingIndexStore {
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

  private class StubControlStore : IndexControlStore {
    var checkpoint: IndexCheckpointRecord? = null
    val excluded = linkedMapOf<String, ExcludedFolderRecord>()
    var onGetExcluded: (() -> Unit)? = null
    var onAddExcluded: (() -> Unit)? = null
    var onRemoveExcluded: (() -> Unit)? = null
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
    override suspend fun getExcludedFolders(): List<ExcludedFolderRecord> {
      onGetExcluded?.invoke()
      return excluded.values.toList()
    }
    override suspend fun addExcludedFolder(record: ExcludedFolderRecord) {
      onAddExcluded?.invoke()
      excluded[record.canonicalPath] = record
      exFlow.value = excluded.values.toList()
    }
    override suspend fun removeExcludedFolder(canonicalPath: String) {
      onRemoveExcluded?.invoke()
      excluded.remove(canonicalPath)
      exFlow.value = excluded.values.toList()
    }
  }

  private fun newViewModel(
    inventory: StubInventoryStore = StubInventoryStore(),
    ocr: StubOcrStore = StubOcrStore(),
    embedding: StubEmbeddingStore = StubEmbeddingStore(),
    control: StubControlStore = StubControlStore(),
    onIndexMutated: suspend () -> Unit = {},
  ): SettingsUiViewModel {
    val prefsFile = File(tempFolder.newFolder(), "app_settings.properties")
    val controller = ResumableIndexController(
      enumerator = FileInventoryEnumerator { _, _ ->
        InventoryEnumerationResult(emptyList(), emptyList(), emptySet())
      },
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embedding,
      indexControlStore = control,
      deviceHealthProvider = DeviceHealthProvider {
        DeviceIndexingConditions(90, isCharging = true, isThermalThrottled = false)
      },
    )
    return SettingsUiViewModel(
      preferenceStore = FileSettingsPreferenceStore(prefsFile),
      onApplyVaultIdleTimeoutMs = { false },
      indexController = controller,
      isIndexStoreWired = true,
      clockEpochMs = { 5_000L },
      onIndexMutated = onIndexMutated,
    )
  }

  private fun metadata(path: String) = IndexedFileMetadata(
    canonicalPath = path,
    volumeId = "primary",
    displayName = File(path).name,
    mimeType = "application/pdf",
    mediaType = IndexableMediaType.PDF,
    sizeBytes = 128L,
    lastModifiedEpochMs = 1_000L,
    indexedAtEpochMs = 2_000L,
  )

  private fun ocrRecord(path: String) = OcrTextRecord(
    canonicalPath = path,
    sourceSizeBytes = 128L,
    sourceLastModifiedEpochMs = 1_000L,
    status = OcrReadinessState.READY,
    extractedText = "sample text",
    detectedScripts = setOf(OcrScript.LATIN),
    pagesProcessed = 1,
    pagesTotal = 1,
    updatedAtEpochMs = 2_000L,
  )

  @Test
  fun refreshExcludedFolders_rethrowsCancellation_withoutErrorMessage() = runTest {
    val control = StubControlStore().apply {
      onGetExcluded = { throw CancellationException("cancelled") }
    }
    val vm = newViewModel(control = control)

    var cancelled = false
    try {
      vm.refreshExcludedFolders()
    } catch (_: CancellationException) {
      cancelled = true
    }

    assertTrue("CancellationException must propagate from refreshExcludedFolders", cancelled)
    assertNull(vm.uiState.value.errorMessage)
    assertNull(vm.uiState.value.statusMessage)
  }

  @Test
  fun addExcludedFolder_rethrowsCancellation_resetsBusy_withoutStatusOrError() = runTest {
    val control = StubControlStore().apply {
      onAddExcluded = { throw CancellationException("cancelled") }
    }
    val vm = newViewModel(control = control)
    val dir = tempFolder.newFolder("excl_cancel")

    var cancelled = false
    try {
      vm.addExcludedFolder(dir.path)
    } catch (_: CancellationException) {
      cancelled = true
    }

    assertTrue("CancellationException must propagate from addExcludedFolder", cancelled)
    assertFalse("isIndexBusy must reset in finally on cancellation", vm.uiState.value.isIndexBusy)
    assertNull(vm.uiState.value.statusMessage)
    assertNull(vm.uiState.value.errorMessage)
  }

  @Test
  fun addExcludedFolder_onOrdinaryException_resetsBusy_andSetsErrorMessage() = runTest {
    val control = StubControlStore().apply {
      onAddExcluded = { throw IllegalStateException("storage unavailable") }
    }
    val vm = newViewModel(control = control)
    val dir = tempFolder.newFolder("excl_err")

    vm.addExcludedFolder(dir.path)

    assertFalse("isIndexBusy must reset in finally on exception", vm.uiState.value.isIndexBusy)
    assertNull(vm.uiState.value.statusMessage)
    assertEquals("storage unavailable", vm.uiState.value.errorMessage)
  }

  @Test
  fun removeExcludedFolder_rethrowsCancellation_resetsBusy_withoutStatusOrError() = runTest {
    val control = StubControlStore().apply {
      onRemoveExcluded = { throw CancellationException("cancelled") }
    }
    val vm = newViewModel(control = control)

    var cancelled = false
    try {
      vm.removeExcludedFolder("/storage/emulated/0/Private")
    } catch (_: CancellationException) {
      cancelled = true
    }

    assertTrue("CancellationException must propagate from removeExcludedFolder", cancelled)
    assertFalse("isIndexBusy must reset in finally on cancellation", vm.uiState.value.isIndexBusy)
    assertNull(vm.uiState.value.statusMessage)
    assertNull(vm.uiState.value.errorMessage)
  }

  @Test
  fun deleteEntireIndex_rethrowsCancellation_resetsBusy_withoutStatusOrError() = runTest {
    val inventory = StubInventoryStore().apply {
      onDeleteAll = { throw CancellationException("cancelled") }
    }
    val vm = newViewModel(inventory = inventory)

    var cancelled = false
    try {
      vm.deleteEntireIndex()
    } catch (_: CancellationException) {
      cancelled = true
    }

    assertTrue("CancellationException must propagate from deleteEntireIndex", cancelled)
    assertFalse("isIndexBusy must reset in finally on cancellation", vm.uiState.value.isIndexBusy)
    assertNull(vm.uiState.value.statusMessage)
    assertNull(vm.uiState.value.errorMessage)
  }

  @Test
  fun addExcludedFolder_afterMidLoopCancellation_doesNotClaimSuccess_andRetryCompletesPurge() = runTest {
    val excludedDir = tempFolder.newFolder("excl_retry")
    val first = File(excludedDir, "a.pdf").canonicalPath
    val second = File(excludedDir, "b.pdf").canonicalPath

    val inventory = StubInventoryStore()
    val ocr = StubOcrStore()
    val control = StubControlStore()
    inventory.upsertFile(metadata(first))
    inventory.upsertFile(metadata(second))
    ocr.upsertOcrRecord(ocrRecord(first))
    ocr.upsertOcrRecord(ocrRecord(second))

    val deleteCalls = AtomicInteger(0)
    inventory.onDeleteByPath = {
      if (deleteCalls.incrementAndGet() == 2) {
        throw CancellationException("interrupted mid-purge")
      }
    }

    val mutatedCalls = AtomicInteger(0)
    val vm = newViewModel(
      inventory = inventory,
      ocr = ocr,
      control = control,
      onIndexMutated = { mutatedCalls.incrementAndGet() },
    )

    var cancelled = false
    try {
      vm.addExcludedFolder(excludedDir.path)
    } catch (_: CancellationException) {
      cancelled = true
    }

    assertTrue("Mid-purge cancellation must propagate", cancelled)
    assertFalse(vm.uiState.value.isIndexBusy)
    assertNull("Cancelled partial cleanup must not publish success", vm.uiState.value.statusMessage)
    assertNull(vm.uiState.value.errorMessage)
    assertEquals(0, mutatedCalls.get())
    assertTrue("Exclusion remains persisted so retry/future scans stay excluded", control.excluded.containsKey(excludedDir.canonicalPath))
    assertEquals("Partial state remains before retry", 1, inventory.map.size)

    // Retry completes the idempotent cleanup cleanly.
    inventory.onDeleteByPath = null
    vm.addExcludedFolder(excludedDir.path)

    assertFalse(vm.uiState.value.isIndexBusy)
    assertTrue(inventory.map.isEmpty())
    assertTrue(ocr.map.isEmpty())
    assertEquals(1, mutatedCalls.get())
    assertEquals(SettingsStatusMessage.ExcludedFolderAdded(excludedDir.path), vm.uiState.value.statusMessage)
  }

  @Test
  fun deleteEntireIndex_afterMidSequenceCancellation_doesNotClaimSuccess_andRetryCompletesWipe() = runTest {
    val path = "/storage/emulated/0/Documents/bill.pdf"
    val inventory = StubInventoryStore()
    val ocr = StubOcrStore()
    val control = StubControlStore()
    inventory.upsertFile(metadata(path))
    ocr.upsertOcrRecord(ocrRecord(path))
    control.saveCheckpoint(
      IndexCheckpointRecord(
        status = IndexRunStatus.COMPLETED,
        pauseReason = IndexPauseReason.NONE,
        lastProcessedCanonicalPath = path,
        processedFilesCount = 1,
        totalFilesCount = 1,
        skippedFilesCount = 0,
        updatedAtEpochMs = 2_000L,
      )
    )
    ocr.onDeleteAll = { throw CancellationException("interrupted mid-wipe") }

    val mutatedCalls = AtomicInteger(0)
    val vm = newViewModel(
      inventory = inventory,
      ocr = ocr,
      control = control,
      onIndexMutated = { mutatedCalls.incrementAndGet() },
    )

    var cancelled = false
    try {
      vm.deleteEntireIndex()
    } catch (_: CancellationException) {
      cancelled = true
    }

    assertTrue("Mid-wipe cancellation must propagate", cancelled)
    assertFalse(vm.uiState.value.isIndexBusy)
    assertNull("Cancelled partial wipe must not publish success", vm.uiState.value.statusMessage)
    assertNull(vm.uiState.value.errorMessage)
    assertEquals(0, mutatedCalls.get())
    assertNotNull("Checkpoint remains until full wipe completes", control.checkpoint)
    assertEquals(1, ocr.map.size)

    // Retry finishes the idempotent wipe.
    ocr.onDeleteAll = null
    vm.deleteEntireIndex()

    assertFalse(vm.uiState.value.isIndexBusy)
    assertTrue(inventory.map.isEmpty())
    assertTrue(ocr.map.isEmpty())
    assertNull(control.checkpoint)
    assertEquals(1, mutatedCalls.get())
    assertEquals(SettingsStatusMessage.EntireIndexDeleted, vm.uiState.value.statusMessage)
  }
}
