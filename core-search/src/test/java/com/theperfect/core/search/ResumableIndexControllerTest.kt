package com.theperfect.core.search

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
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.InventoryEnumerationResult
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase S5 unit and crash-injection tests:
 * 1. Incremental indexing (only changed size/mtime reprocessed).
 * 2. Pause & resume on low battery and thermal pressure with persisted progress.
 * 3. Folder exclusion + purging previously indexed files and embeddings.
 * 4. One-click index deletion clearing inventory, OCR, embeddings, and checkpoint.
 * 5. Crash injection mid-run + clean restart resume without duplicating committed work.
 */
class ResumableIndexControllerTest {

  private class FakeInventoryStore : FileInventoryStore {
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

  private class FakeOcrStore : OcrTextStore {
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

  private class FakeEmbeddingStore : EmbeddingIndexStore {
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

  private fun sampleFile(
    path: String,
    sizeBytes: Long = 1024L,
    lastModified: Long = 1000L,
  ) = IndexedFileMetadata(
    canonicalPath = path,
    volumeId = "primary",
    displayName = path.substringAfterLast('/'),
    mimeType = "text/plain",
    mediaType = IndexableMediaType.TEXT,
    sizeBytes = sizeBytes,
    lastModifiedEpochMs = lastModified,
    indexedAtEpochMs = 2000L,
  )

  private val basePolicy = IndexScanPolicy(
    vaultRootPaths = setOf("/data/user/0/com.theperfectfilemanager/files/vault"),
  )

  @Test
  fun incrementalIndexing_onlyReprocessesChangedFilesAndExcludesVault() = runTest {
    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embeddings = FakeEmbeddingStore()
    val control = FakeControlStore()
    var filesOnDisk = listOf(
      sampleFile("/storage/primary/Docs/a.txt", sizeBytes = 100, lastModified = 1000),
      sampleFile("/storage/primary/Docs/b.txt", sizeBytes = 200, lastModified = 1000),
      sampleFile("/data/user/0/com.theperfectfilemanager/files/vault/secret.txt", sizeBytes = 50, lastModified = 1000),
    )
    val processedPaths = mutableListOf<String>()

    val controller = ResumableIndexController(
      enumerator = FileInventoryEnumerator { _, _ ->
        InventoryEnumerationResult(
          discoveredFiles = filesOnDisk,
          skippedFiles = emptyList(),
          mountedVolumeIds = setOf("primary"),
        )
      },
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      indexControlStore = control,
      onFileIndexed = { processedPaths.add(it.canonicalPath) },
    )

    val run1 = controller.runOrResume(basePolicy, nowEpochMs = 3000)
    assertEquals(IndexRunStatus.COMPLETED, run1.status)
    assertEquals(2, run1.insertedOrUpdatedCount)
    assertEquals(1, run1.vaultRejectedCount)
    assertEquals(listOf("/storage/primary/Docs/a.txt", "/storage/primary/Docs/b.txt"), processedPaths)

    // Second run with zero changes must reprocess nothing.
    processedPaths.clear()
    val run2 = controller.runOrResume(basePolicy, nowEpochMs = 3100)
    assertEquals(0, run2.insertedOrUpdatedCount)
    assertEquals(2, run2.unchangedCount)
    assertTrue(processedPaths.isEmpty())

    // Modify only b.txt size/mtime -> only b.txt must be reprocessed.
    filesOnDisk = listOf(
      sampleFile("/storage/primary/Docs/a.txt", sizeBytes = 100, lastModified = 1000),
      sampleFile("/storage/primary/Docs/b.txt", sizeBytes = 250, lastModified = 2500),
    )
    val run3 = controller.runOrResume(basePolicy, nowEpochMs = 3200)
    assertEquals(1, run3.insertedOrUpdatedCount)
    assertEquals(1, run3.unchangedCount)
    assertEquals(listOf("/storage/primary/Docs/b.txt"), processedPaths)
  }

  @Test
  fun pauseAndResume_haltsOnLowBatteryAndThermalPressureAndSavesProgress() = runTest {
    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embeddings = FakeEmbeddingStore()
    val control = FakeControlStore()
    val files = listOf(
      sampleFile("/storage/primary/Docs/1.txt"),
      sampleFile("/storage/primary/Docs/2.txt"),
      sampleFile("/storage/primary/Docs/3.txt"),
    )

    var currentHealth = DeviceIndexingConditions(batteryPercent = 80, isCharging = false, isThermalThrottled = false)
    val indexed = mutableListOf<String>()

    val controller = ResumableIndexController(
      enumerator = FileInventoryEnumerator { _, _ ->
        InventoryEnumerationResult(files, emptyList(), setOf("primary"))
      },
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      indexControlStore = control,
      deviceHealthProvider = DeviceHealthProvider { currentHealth },
      onFileIndexed = {
        indexed.add(it.canonicalPath)
        // Drop battery below 20% while discharging after committing file #1.
        if (indexed.size == 1) {
          currentHealth = DeviceIndexingConditions(batteryPercent = 14, isCharging = false, isThermalThrottled = false)
        }
      },
    )

    val pausedLowBattery = controller.runOrResume(basePolicy, nowEpochMs = 4000)
    assertEquals(IndexRunStatus.PAUSED, pausedLowBattery.status)
    assertEquals(IndexPauseReason.LOW_BATTERY, pausedLowBattery.pauseReason)
    assertEquals(1, pausedLowBattery.processedFilesCount)
    assertEquals("/storage/primary/Docs/1.txt", control.getCheckpoint()?.lastProcessedCanonicalPath)

    // Thermal pressure while plugged in must still pause cleanly.
    currentHealth = DeviceIndexingConditions(batteryPercent = 14, isCharging = true, isThermalThrottled = true)
    val pausedThermal = controller.runOrResume(basePolicy, nowEpochMs = 4100)
    assertEquals(IndexRunStatus.PAUSED, pausedThermal.status)
    assertEquals(IndexPauseReason.THERMAL_PRESSURE, pausedThermal.pauseReason)

    // Restore normal charging/thermal state -> resumes from file #2 and completes without redoing #1.
    currentHealth = DeviceIndexingConditions(batteryPercent = 14, isCharging = true, isThermalThrottled = false)
    val resumed = controller.runOrResume(basePolicy, nowEpochMs = 4200)
    assertEquals(IndexRunStatus.COMPLETED, resumed.status)
    assertEquals(IndexPauseReason.NONE, resumed.pauseReason)
    assertEquals("/storage/primary/Docs/1.txt", resumed.resumedFromPath)
    assertEquals(3, resumed.processedFilesCount)
    assertEquals(
      listOf("/storage/primary/Docs/1.txt", "/storage/primary/Docs/2.txt", "/storage/primary/Docs/3.txt"),
      indexed,
    )
  }

  @Test
  fun excludeFolders_purgesExistingEntriesAndSkipsOnFutureRuns() = runTest {
    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embeddings = FakeEmbeddingStore()
    val control = FakeControlStore()
    val files = listOf(
      sampleFile("/storage/primary/Keep/doc.txt"),
      sampleFile("/storage/primary/PrivateFolder/draft.txt"),
    )

    val controller = ResumableIndexController(
      enumerator = FileInventoryEnumerator { policy, _ ->
        val filtered = files.filter { file ->
          policy.excludedFolderPaths.none { ex -> file.canonicalPath.startsWith("$ex/") }
        }
        InventoryEnumerationResult(filtered, emptyList(), setOf("primary"))
      },
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      indexControlStore = control,
    )

    controller.runOrResume(basePolicy, nowEpochMs = 5000)
    ocr.upsertOcrRecord(
      OcrTextRecord(
        canonicalPath = "/storage/primary/PrivateFolder/draft.txt",
        sourceSizeBytes = 1024,
        sourceLastModifiedEpochMs = 1000,
        status = OcrReadinessState.READY,
        extractedText = "private text",
        detectedScripts = emptySet(),
        pagesProcessed = 1,
        pagesTotal = 1,
        updatedAtEpochMs = 5001,
      )
    )
    embeddings.replaceEmbeddingsForFile(
      canonicalPath = "/storage/primary/PrivateFolder/draft.txt",
      modality = EmbeddingModality.TEXT,
      records = listOf(
        EmbeddingVectorRecord(
          canonicalPath = "/storage/primary/PrivateFolder/draft.txt",
          chunkIndex = 0,
          modality = EmbeddingModality.TEXT,
          modelId = "fake-v1",
          vector = floatArrayOf(1f, 0f),
          sourceSizeBytes = 1024,
          sourceLastModifiedEpochMs = 1000,
          updatedAtEpochMs = 5002,
        )
      ),
    )

    // Excluding folder must immediately purge inventory, OCR, and embeddings for that subtree.
    controller.addExcludedFolder("/storage/primary/PrivateFolder", nowEpochMs = 5100)
    assertEquals(listOf("/storage/primary/Keep/doc.txt"), inventory.getAllIndexedFiles().map { it.canonicalPath })
    assertTrue(ocr.getAllOcrRecords().isEmpty())
    assertTrue(embeddings.getAllEmbeddings().isEmpty())

    // Subsequent indexing run must keep excluded folder out.
    controller.runOrResume(basePolicy, nowEpochMs = 5200)
    assertEquals(listOf("/storage/primary/Keep/doc.txt"), inventory.getAllIndexedFiles().map { it.canonicalPath })
  }

  @Test
  fun deleteEntireIndex_wipesInventoryOcrEmbeddingsAndCheckpoint() = runTest {
    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embeddings = FakeEmbeddingStore()
    val control = FakeControlStore()
    val file = sampleFile("/storage/primary/Docs/receipt.txt")

    val controller = ResumableIndexController(
      enumerator = FileInventoryEnumerator { _, _ ->
        InventoryEnumerationResult(listOf(file), emptyList(), setOf("primary"))
      },
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      indexControlStore = control,
    )

    controller.runOrResume(basePolicy, nowEpochMs = 6000)
    embeddings.replaceEmbeddingsForFile(
      canonicalPath = file.canonicalPath,
      modality = EmbeddingModality.TEXT,
      records = listOf(
        EmbeddingVectorRecord(
          canonicalPath = file.canonicalPath,
          chunkIndex = 0,
          modality = EmbeddingModality.TEXT,
          modelId = "fake-v1",
          vector = floatArrayOf(0f, 1f),
          sourceSizeBytes = 1024,
          sourceLastModifiedEpochMs = 1000,
          updatedAtEpochMs = 6001,
        )
      ),
    )
    assertNotNull(control.getCheckpoint())

    controller.deleteEntireIndex()
    assertTrue(inventory.getAllIndexedFiles().isEmpty())
    assertTrue(ocr.getAllOcrRecords().isEmpty())
    assertTrue(embeddings.getAllEmbeddings().isEmpty())
    assertNull(control.getCheckpoint())
  }

  @Test
  fun crashInjection_recoversFromDurableCheckpointAfterRestartWithoutDuplicates() = runTest {
    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embeddings = FakeEmbeddingStore()
    val control = FakeControlStore()
    val files = listOf(
      sampleFile("/storage/primary/Docs/f1.txt"),
      sampleFile("/storage/primary/Docs/f2.txt"),
      sampleFile("/storage/primary/Docs/f3.txt"),
      sampleFile("/storage/primary/Docs/f4.txt"),
    )
    val processedOrder = mutableListOf<String>()

    // First run crashes abruptly right before committing f3.txt.
    val crashingController = ResumableIndexController(
      enumerator = FileInventoryEnumerator { _, _ ->
        InventoryEnumerationResult(files, emptyList(), setOf("primary"))
      },
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      indexControlStore = control,
      onFileIndexed = { processedOrder.add(it.canonicalPath) },
      beforeFileCommitHook = { file ->
        if (file.canonicalPath.endsWith("f3.txt")) {
          throw IllegalStateException("Injected process crash before f3.txt")
        }
      },
    )

    var crashed = false
    try {
      crashingController.runOrResume(basePolicy, nowEpochMs = 7000)
    } catch (_: IllegalStateException) {
      crashed = true
    }
    assertTrue("Simulated crash must occur", crashed)
    assertEquals(IndexRunStatus.RUNNING, control.getCheckpoint()?.status)
    assertEquals("/storage/primary/Docs/f2.txt", control.getCheckpoint()?.lastProcessedCanonicalPath)
    assertEquals(2, control.getCheckpoint()?.processedFilesCount)

    // Instantiate a brand-new controller (simulating app restart) sharing persisted stores.
    val restartedController = ResumableIndexController(
      enumerator = FileInventoryEnumerator { _, _ ->
        InventoryEnumerationResult(files, emptyList(), setOf("primary"))
      },
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      indexControlStore = control,
      onFileIndexed = { processedOrder.add(it.canonicalPath) },
    )

    val resumed = restartedController.runOrResume(basePolicy, nowEpochMs = 7500)
    assertEquals(IndexRunStatus.COMPLETED, resumed.status)
    assertEquals("/storage/primary/Docs/f2.txt", resumed.resumedFromPath)
    assertEquals(2, resumed.insertedOrUpdatedCount)
    assertEquals(2, resumed.unchangedCount)
    assertEquals(4, resumed.processedFilesCount)
    assertEquals(
      "Each file f1..f4 must be indexed exactly once across crash + restart",
      listOf(
        "/storage/primary/Docs/f1.txt",
        "/storage/primary/Docs/f2.txt",
        "/storage/primary/Docs/f3.txt",
        "/storage/primary/Docs/f4.txt",
      ),
      processedOrder,
    )
  }

  @Test
  fun resumeAfterPauseAtC_doesNotSkipUnindexedFilesAAndBBeforeCheckpoint() = runTest {
    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embeddings = FakeEmbeddingStore()
    val control = FakeControlStore()

    val fileA = sampleFile("/storage/primary/Docs/A.txt")
    val fileB = sampleFile("/storage/primary/Docs/B.txt")
    val fileC = sampleFile("/storage/primary/Docs/C.txt")
    val fileD = sampleFile("/storage/primary/Docs/D.txt")

    var discovered = listOf(fileC, fileD)
    val indexedPaths = mutableListOf<String>()

    lateinit var controller: ResumableIndexController
    controller = ResumableIndexController(
      enumerator = FileInventoryEnumerator { _, _ ->
        InventoryEnumerationResult(discovered, emptyList(), setOf("primary"))
      },
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      indexControlStore = control,
      onFileIndexed = { record ->
        indexedPaths.add(record.canonicalPath)
        if (record.canonicalPath == fileC.canonicalPath) {
          controller.requestPause()
        }
      },
    )

    // Run 1 commits C and pauses right after C.
    val paused = controller.runOrResume(basePolicy, nowEpochMs = 8000)
    assertEquals(IndexRunStatus.PAUSED, paused.status)
    assertEquals(IndexPauseReason.USER_REQUESTED, paused.pauseReason)
    assertEquals(fileC.canonicalPath, control.getCheckpoint()?.lastProcessedCanonicalPath)

    // Before resume, A and B exist alongside C and D (all 4 files A, B, C, D on disk).
    discovered = listOf(fileA, fileB, fileC, fileD)
    controller.clearPauseRequest()
    val resumed = controller.runOrResume(basePolicy, nowEpochMs = 8500)

    assertEquals(IndexRunStatus.COMPLETED, resumed.status)
    assertEquals(
      "A, B, and D must not be skipped on resume after checkpoint C",
      listOf(fileA.canonicalPath, fileB.canonicalPath, fileC.canonicalPath, fileD.canonicalPath),
      inventory.getAllIndexedFiles().map { it.canonicalPath }.sorted(),
    )
    assertEquals(
      "C must not be duplicated, while unfinished A, B, and D must all be processed",
      listOf(fileC.canonicalPath, fileA.canonicalPath, fileB.canonicalPath, fileD.canonicalPath),
      indexedPaths,
    )
    assertEquals(3, resumed.insertedOrUpdatedCount)
    assertEquals(1, resumed.unchangedCount)
  }

  @Test
  fun resumeAfterPauseAtC_reprocessesModifiedFileBeforeCheckpointAndCompletesRemaining() = runTest {
    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embeddings = FakeEmbeddingStore()
    val control = FakeControlStore()

    val fileA = sampleFile("/storage/primary/Docs/A.txt", sizeBytes = 100, lastModified = 1000)
    val fileB = sampleFile("/storage/primary/Docs/B.txt", sizeBytes = 200, lastModified = 1000)
    val fileC = sampleFile("/storage/primary/Docs/C.txt", sizeBytes = 300, lastModified = 1000)
    val fileD = sampleFile("/storage/primary/Docs/D.txt", sizeBytes = 400, lastModified = 1000)

    var discovered = listOf(fileA, fileB, fileC, fileD)
    val indexedOnResume = mutableListOf<String>()
    var isResumePhase = false

    lateinit var controller: ResumableIndexController
    controller = ResumableIndexController(
      enumerator = FileInventoryEnumerator { _, _ ->
        InventoryEnumerationResult(discovered, emptyList(), setOf("primary"))
      },
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      indexControlStore = control,
      onFileIndexed = { record ->
        if (isResumePhase) {
          indexedOnResume.add(record.canonicalPath)
        }
        if (!isResumePhase && record.canonicalPath == fileC.canonicalPath) {
          controller.requestPause()
        }
      },
    )

    // Run 1 indexes A, B, C and pauses right after C.
    val paused = controller.runOrResume(basePolicy, nowEpochMs = 9000)
    assertEquals(IndexRunStatus.PAUSED, paused.status)
    assertEquals(fileC.canonicalPath, control.getCheckpoint()?.lastProcessedCanonicalPath)

    // While paused, B is modified before resuming.
    val modifiedFileB = fileB.copy(sizeBytes = 999, lastModifiedEpochMs = 9200)
    discovered = listOf(fileA, modifiedFileB, fileC, fileD)
    isResumePhase = true
    controller.clearPauseRequest()

    val resumed = controller.runOrResume(basePolicy, nowEpochMs = 9500)
    assertEquals(IndexRunStatus.COMPLETED, resumed.status)
    assertEquals(
      "Modified B before checkpoint and unfinished D after checkpoint must both be processed",
      listOf(fileB.canonicalPath, fileD.canonicalPath),
      indexedOnResume,
    )
    assertEquals(999L, inventory.map[fileB.canonicalPath]?.sizeBytes)
    assertEquals(2, resumed.insertedOrUpdatedCount)
    assertEquals(2, resumed.unchangedCount)
  }

  @Test
  fun runOrResume_runsBlockingEnumerationOffCallerThread() {
    val callerThreadName = "test-caller-main-thread"
    val callerDispatcher = Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, callerThreadName)
    }.asCoroutineDispatcher()

    try {
      val inventory = FakeInventoryStore()
      val ocr = FakeOcrStore()
      val embeddings = FakeEmbeddingStore()
      val control = FakeControlStore()
      val callerThread = AtomicReference<Thread?>(null)
      val enumeratorThread = AtomicReference<Thread?>(null)

      val controller = ResumableIndexController(
        enumerator = FileInventoryEnumerator { _, _ ->
          enumeratorThread.set(Thread.currentThread())
          InventoryEnumerationResult(
            discoveredFiles = listOf(sampleFile("/storage/primary/Docs/io_check.txt")),
            skippedFiles = emptyList(),
            mountedVolumeIds = setOf("primary"),
          )
        },
        fileInventoryStore = inventory,
        ocrTextStore = ocr,
        embeddingIndexStore = embeddings,
        indexControlStore = control,
      )

      val result = runBlocking(callerDispatcher) {
        callerThread.set(Thread.currentThread())
        assertTrue(
          "Test must start on the named caller dispatcher thread",
          Thread.currentThread().name.startsWith(callerThreadName),
        )
        controller.runOrResume(basePolicy, nowEpochMs = 10_000L)
      }

      assertEquals(IndexRunStatus.COMPLETED, result.status)
      assertNotNull("Enumerator must have executed", enumeratorThread.get())
      assertNotEquals(
        "Blocking enumeration must not execute on the caller dispatcher thread",
        callerThread.get(),
        enumeratorThread.get(),
      )
      assertFalse(
        "Enumerator thread name must not match caller thread prefix: ${enumeratorThread.get()?.name}",
        enumeratorThread.get()!!.name.startsWith(callerThreadName),
      )
    } finally {
      callerDispatcher.close()
    }
  }

  @Test
  fun addExcludedFolder_runsBlockingStoreAndCanonicalizationOffCallerThread() {
    val callerThreadName = "test-caller-main-thread"
    val callerDispatcher = Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, callerThreadName)
    }.asCoroutineDispatcher()

    try {
      val callerThread = AtomicReference<Thread?>(null)
      val inventoryReadThread = AtomicReference<Thread?>(null)
      val delegateInventory = FakeInventoryStore()
      val ocr = FakeOcrStore()
      val embeddings = FakeEmbeddingStore()
      val control = FakeControlStore()
      val spyInventory = object : FileInventoryStore by delegateInventory {
        override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> {
          inventoryReadThread.set(Thread.currentThread())
          return delegateInventory.getAllIndexedFiles()
        }
      }

      val controller = ResumableIndexController(
        enumerator = FileInventoryEnumerator { _, _ ->
          InventoryEnumerationResult(emptyList(), emptyList(), setOf("primary"))
        },
        fileInventoryStore = spyInventory,
        ocrTextStore = ocr,
        embeddingIndexStore = embeddings,
        indexControlStore = control,
      )

      runBlocking(callerDispatcher) {
        delegateInventory.upsertFile(sampleFile("/storage/primary/PrivateFolder/doc.txt"))
        callerThread.set(Thread.currentThread())
        assertTrue(
          "Test must start on the named caller dispatcher thread",
          Thread.currentThread().name.startsWith(callerThreadName),
        )
        controller.addExcludedFolder("/storage/primary/PrivateFolder", nowEpochMs = 11_000L)
      }

      assertTrue(delegateInventory.map.isEmpty())
      assertNotNull("Inventory scan must have executed", inventoryReadThread.get())
      assertNotEquals(
        "addExcludedFolder must not execute blocking I/O on the caller dispatcher thread",
        callerThread.get(),
        inventoryReadThread.get(),
      )
      assertFalse(
        "addExcludedFolder thread name must not match caller thread prefix: ${inventoryReadThread.get()?.name}",
        inventoryReadThread.get()!!.name.startsWith(callerThreadName),
      )
    } finally {
      callerDispatcher.close()
    }
  }

  @Test
  fun removeExcludedFolder_runsStoreAndCanonicalizationOffCallerThread() {
    val callerThreadName = "test-caller-main-thread"
    val callerDispatcher = Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, callerThreadName)
    }.asCoroutineDispatcher()

    try {
      val control = FakeControlStore()
      val storeThread = AtomicReference<Thread?>(null)
      val spyControl = object : IndexControlStore by control {
        override suspend fun removeExcludedFolder(canonicalPath: String) {
          storeThread.set(Thread.currentThread())
          control.removeExcludedFolder(canonicalPath)
        }
      }
      val controller = ResumableIndexController(
        enumerator = FileInventoryEnumerator { _, _ ->
          InventoryEnumerationResult(emptyList(), emptyList(), setOf("primary"))
        },
        fileInventoryStore = FakeInventoryStore(),
        ocrTextStore = FakeOcrStore(),
        embeddingIndexStore = FakeEmbeddingStore(),
        indexControlStore = spyControl,
      )

      runBlocking(callerDispatcher) {
        assertTrue(
          "Test must start on the named caller dispatcher thread",
          Thread.currentThread().name.startsWith(callerThreadName),
        )
        controller.removeExcludedFolder("/storage/primary/PrivateFolder")
      }

      assertNotNull("Store must have been called", storeThread.get())
      assertFalse(
        "removeExcludedFolder must not run store or canonicalization on caller thread: ${storeThread.get()?.name}",
        storeThread.get()!!.name.startsWith(callerThreadName),
      )
    } finally {
      callerDispatcher.close()
    }
  }
}
