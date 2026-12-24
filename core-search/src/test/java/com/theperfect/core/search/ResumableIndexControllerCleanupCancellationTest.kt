package com.theperfect.core.search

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
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Deterministic tests for ResumableIndexController B3 / SET-001 guarantees:
 * - Cooperative cancellation checks (ensureActive) stop partial multi-store cleanup promptly.
 * - Multi-store cleanup is retry-safe and idempotent (not claimed atomic).
 * - deleteEntireIndex executes off the caller thread on Dispatchers.IO.
 */
class ResumableIndexControllerCleanupCancellationTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class FakeInventoryStore : FileInventoryStore {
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

  private class FakeOcrStore : OcrTextStore {
    val map = linkedMapOf<String, OcrTextRecord>()
    var deleteAllCalls = 0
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
      deleteAllCalls += 1
      map.clear()
      flow.value = emptyList()
    }
  }

  private class FakeEmbeddingStore : EmbeddingIndexStore {
    val rows = mutableListOf<EmbeddingVectorRecord>()
    var deleteAllCalls = 0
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
      deleteAllCalls += 1
      rows.clear()
      countFlow.value = 0
    }
  }

  private class FakeControlStore : IndexControlStore {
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

  private fun controller(
    inventory: FakeInventoryStore,
    ocr: FakeOcrStore,
    embedding: FakeEmbeddingStore,
    control: FakeControlStore,
  ) = ResumableIndexController(
    enumerator = FileInventoryEnumerator { _, _ ->
      InventoryEnumerationResult(emptyList(), emptyList(), emptySet())
    },
    fileInventoryStore = inventory,
    ocrTextStore = ocr,
    embeddingIndexStore = embedding,
    indexControlStore = control,
  )

  private fun metadata(path: String) = IndexedFileMetadata(
    canonicalPath = path,
    volumeId = "primary",
    displayName = File(path).name,
    mimeType = "application/pdf",
    mediaType = IndexableMediaType.PDF,
    sizeBytes = 64L,
    lastModifiedEpochMs = 1_000L,
    indexedAtEpochMs = 2_000L,
  )

  private fun ocrRecord(path: String) = OcrTextRecord(
    canonicalPath = path,
    sourceSizeBytes = 64L,
    sourceLastModifiedEpochMs = 1_000L,
    status = OcrReadinessState.READY,
    extractedText = "text",
    detectedScripts = setOf(OcrScript.LATIN),
    pagesProcessed = 1,
    pagesTotal = 1,
    updatedAtEpochMs = 2_000L,
  )

  @Test
  fun addExcludedFolder_completesPurgeWhenCallerCancelledAfterPersistence_preservingPrivacy() = runBlocking {
    val dir = tempFolder.newFolder("purge_cancel")
    val first = File(dir, "1.pdf").canonicalPath
    val second = File(dir, "2.pdf").canonicalPath

    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embedding = FakeEmbeddingStore()
    val control = FakeControlStore()
    inventory.upsertFile(metadata(first))
    inventory.upsertFile(metadata(second))
    ocr.upsertOcrRecord(ocrRecord(first))
    ocr.upsertOcrRecord(ocrRecord(second))

    val ctrl = controller(inventory, ocr, embedding, control)
    val jobRef = AtomicReference<Job?>(null)

    inventory.onDeleteByPath = {
      jobRef.get()?.cancel(CancellationException("cancel caller during purge"))
    }

    val job = launch {
      ctrl.addExcludedFolder(dir.path, nowEpochMs = 10_000L)
    }
    jobRef.set(job)
    job.join()

    assertTrue("Exclusion must stay persisted", control.excluded.containsKey(dir.canonicalPath))
    assertTrue("FB-002 NonCancellable purge must leave zero excluded inventory entries", inventory.map.isEmpty())
    assertTrue("FB-002 NonCancellable purge must leave zero excluded OCR entries", ocr.map.isEmpty())
  }

  @Test
  fun addExcludedFolder_whenStoreThrowsCancellation_propagatesAndRetryFinishesIdempotently() = runBlocking {
    val dir = tempFolder.newFolder("purge_store_cancel")
    val first = File(dir, "1.pdf").canonicalPath
    val second = File(dir, "2.pdf").canonicalPath

    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embedding = FakeEmbeddingStore()
    val control = FakeControlStore()
    inventory.upsertFile(metadata(first))
    inventory.upsertFile(metadata(second))
    ocr.upsertOcrRecord(ocrRecord(first))
    ocr.upsertOcrRecord(ocrRecord(second))

    val ctrl = controller(inventory, ocr, embedding, control)
    var calls = 0
    inventory.onDeleteByPath = {
      calls += 1
      if (calls == 2) throw CancellationException("store cancelled mid-purge")
    }

    var sawCancellation = false
    try {
      ctrl.addExcludedFolder(dir.path, nowEpochMs = 10_000L)
    } catch (_: CancellationException) {
      sawCancellation = true
    }

    assertTrue("Store CancellationException must propagate", sawCancellation)
    assertTrue("Exclusion must stay persisted", control.excluded.containsKey(dir.canonicalPath))
    assertEquals(1, inventory.map.size)
    assertTrue(inventory.map.containsKey(second))

    inventory.onDeleteByPath = null
    ctrl.addExcludedFolder(dir.path, nowEpochMs = 10_500L)
    assertTrue(inventory.map.isEmpty())
    assertTrue(ocr.map.isEmpty())
  }

  @Test
  fun deleteEntireIndex_stopsBetweenStoresWhenCancelled_andRetryCompletesWipe() = runBlocking {
    val path = "/storage/emulated/0/Documents/a.pdf"
    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embedding = FakeEmbeddingStore()
    val control = FakeControlStore()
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

    val ctrl = controller(inventory, ocr, embedding, control)
    val jobRef = AtomicReference<Job?>(null)
    val sawCancellation = CompletableDeferred<Boolean>()

    inventory.onDeleteAll = {
      jobRef.get()?.cancel(CancellationException("stop wipe"))
    }

    val job = launch {
      try {
        ctrl.deleteEntireIndex()
        sawCancellation.complete(false)
      } catch (_: CancellationException) {
        sawCancellation.complete(true)
      }
    }
    jobRef.set(job)
    job.join()

    assertTrue("deleteEntireIndex must stop cooperatively via ensureActive()", sawCancellation.await())
    assertEquals("ocrTextStore.deleteAll must not run after cancellation", 0, ocr.deleteAllCalls)
    assertEquals("embeddingIndexStore.deleteAll must not run after cancellation", 0, embedding.deleteAllCalls)
    assertNotNull("Checkpoint must remain after cancelled wipe", control.checkpoint)

    // Retry completes idempotent wipe.
    inventory.onDeleteAll = null
    ctrl.deleteEntireIndex()
    assertTrue(inventory.map.isEmpty())
    assertTrue(ocr.map.isEmpty())
    assertEquals(1, ocr.deleteAllCalls)
    assertEquals(1, embedding.deleteAllCalls)
    assertNull(control.checkpoint)
  }

  @Test
  fun deleteEntireIndex_runsStoreClearsOffCallerThread() = runBlocking {
    val callerExecutor = Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, "b3-caller-thread")
    }
    val deleteThread = AtomicReference<Thread?>(null)
    try {
      val inventory = FakeInventoryStore().apply {
        onDeleteAll = { deleteThread.set(Thread.currentThread()) }
      }
      val ctrl = controller(inventory, FakeOcrStore(), FakeEmbeddingStore(), FakeControlStore())
      val dispatcher = callerExecutor.asCoroutineDispatcher()
      launch(dispatcher) {
        ctrl.deleteEntireIndex()
      }.join()

      val observed = deleteThread.get()
      assertNotNull(observed)
      assertFalse(
        "deleteEntireIndex must not run blocking store clears on caller thread: ${observed?.name}",
        observed!!.name.startsWith("b3-caller-thread"),
      )
    } finally {
      callerExecutor.shutdownNow()
    }
  }
}
