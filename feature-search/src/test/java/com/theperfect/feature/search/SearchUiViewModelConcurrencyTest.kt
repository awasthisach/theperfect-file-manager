package com.theperfect.feature.search

import com.theperfect.core.model.search.AllFilesAccessGate
import com.theperfect.core.model.search.AllFilesAccessStatus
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
import com.theperfect.core.model.search.IndexRunStatus
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.InventoryEnumerationResult
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.search.LicenseGatedTextEmbeddingProvider
import com.theperfect.core.search.LocalFileSearchCoordinator
import com.theperfect.core.search.ResumableIndexController
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchUiViewModelConcurrencyTest {

  private class SuspendingInventoryStore : FileInventoryStore {
    val map = linkedMapOf<String, IndexedFileMetadata>()
    private val flow = MutableStateFlow<List<IndexedFileMetadata>>(emptyList())
    var onGetAll: (suspend () -> List<IndexedFileMetadata>)? = null
    var onCount: (suspend () -> Int)? = null

    override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> = flow

    override suspend fun countIndexedFiles(): Int = onCount?.invoke() ?: map.size

    override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> =
      onGetAll?.invoke() ?: map.values.toList()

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

  private class EmptyOcrStore : OcrTextStore {
    private val flow = MutableStateFlow<List<OcrTextRecord>>(emptyList())
    override fun observeAllOcrRecords(): Flow<List<OcrTextRecord>> = flow
    override suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord? = null
    override suspend fun getAllOcrRecords(): List<OcrTextRecord> = emptyList()
    override suspend fun upsertOcrRecord(record: OcrTextRecord) = Unit
    override suspend fun deleteByCanonicalPath(canonicalPath: String) = Unit
    override suspend fun deleteAll() = Unit
  }

  private class EmptyEmbeddingStore : EmbeddingIndexStore {
    private val flow = MutableStateFlow(0)
    override fun observeEmbeddingCount(): Flow<Int> = flow
    override suspend fun getEmbeddingsForFile(canonicalPath: String): List<EmbeddingVectorRecord> = emptyList()
    override suspend fun getEmbeddingsByModality(modality: EmbeddingModality): List<EmbeddingVectorRecord> = emptyList()
    override suspend fun getAllEmbeddings(): List<EmbeddingVectorRecord> = emptyList()
    override suspend fun replaceEmbeddingsForFile(
      canonicalPath: String,
      modality: EmbeddingModality,
      records: List<EmbeddingVectorRecord>,
    ) = Unit
    override suspend fun deleteByCanonicalPath(canonicalPath: String) = Unit
    override suspend fun deleteAll() = Unit
  }

  private class SuspendingControlStore : IndexControlStore {
    var checkpoint: IndexCheckpointRecord? = null
    val excluded = linkedMapOf<String, ExcludedFolderRecord>()
    var onGetCheckpoint: (suspend () -> IndexCheckpointRecord?)? = null
    var onAddExcluded: (suspend (ExcludedFolderRecord) -> Unit)? = null
    var onRemoveExcluded: (suspend (String) -> Unit)? = null
    var onClearCheckpoint: (suspend () -> Unit)? = null
    private val cpFlow = MutableStateFlow<IndexCheckpointRecord?>(null)
    private val exFlow = MutableStateFlow<List<ExcludedFolderRecord>>(emptyList())

    override fun observeCheckpoint(): Flow<IndexCheckpointRecord?> = cpFlow
    override suspend fun getCheckpoint(): IndexCheckpointRecord? =
      onGetCheckpoint?.invoke() ?: checkpoint
    override suspend fun saveCheckpoint(record: IndexCheckpointRecord) {
      checkpoint = record
      cpFlow.value = record
    }
    override suspend fun clearCheckpoint() {
      onClearCheckpoint?.invoke()
      checkpoint = null
      cpFlow.value = null
    }
    override fun observeExcludedFolders(): Flow<List<ExcludedFolderRecord>> = exFlow
    override suspend fun getExcludedFolders(): List<ExcludedFolderRecord> = excluded.values.toList()
    override suspend fun addExcludedFolder(record: ExcludedFolderRecord) {
      onAddExcluded?.invoke(record)
      excluded[record.canonicalPath] = record
      exFlow.value = excluded.values.toList()
    }
    override suspend fun removeExcludedFolder(canonicalPath: String) {
      onRemoveExcluded?.invoke(canonicalPath)
      excluded.remove(canonicalPath)
      exFlow.value = excluded.values.toList()
    }
  }

  private fun doc(path: String, name: String): IndexedFileMetadata = IndexedFileMetadata(
    canonicalPath = path,
    volumeId = "primary",
    displayName = name,
    mimeType = "text/plain",
    mediaType = IndexableMediaType.DOCUMENT,
    sizeBytes = 128L,
    lastModifiedEpochMs = 1_000L,
    indexedAtEpochMs = 1_000L,
  )

  private fun buildVm(
    inventory: SuspendingInventoryStore = SuspendingInventoryStore(),
    control: SuspendingControlStore = SuspendingControlStore(),
    enumerator: FileInventoryEnumerator = FileInventoryEnumerator { _, _ ->
      InventoryEnumerationResult(emptyList(), emptyList(), setOf("primary"))
    },
    isIndexStoreWired: Boolean = true,
    onFileIndexed: suspend (IndexedFileMetadata) -> Unit = {},
  ): SearchUiViewModel {
    val ocr = EmptyOcrStore()
    val embeddings = EmptyEmbeddingStore()
    return SearchUiViewModel(
      searchCoordinator = LocalFileSearchCoordinator(
        fileInventoryStore = inventory,
        ocrTextStore = ocr,
        embeddingIndexStore = embeddings,
        textProvider = LicenseGatedTextEmbeddingProvider(),
      ),
      indexController = ResumableIndexController(
        enumerator = enumerator,
        fileInventoryStore = inventory,
        ocrTextStore = ocr,
        embeddingIndexStore = embeddings,
        indexControlStore = control,
        deviceHealthProvider = DeviceHealthProvider {
          DeviceIndexingConditions(batteryPercent = 90, isCharging = true, isThermalThrottled = false)
        },
        onFileIndexed = onFileIndexed,
      ),
      indexControlStore = control,
      basePolicyProvider = { IndexScanPolicy(vaultRootPaths = setOf("/vault")) },
      clockEpochMs = { 10_000L },
      isIndexStoreWired = isIndexStoreWired,
      allFilesAccessGate = AllFilesAccessGate { AllFilesAccessStatus.GRANTED },
    )
  }

  @Test
  fun submitSearch_whenNewerSearchBFinishesBeforeA_ADoesNotOverwriteB() = runTest(timeout = 10.seconds) {
    val inventory = SuspendingInventoryStore()
    val alphaDoc = doc("/storage/docs/alpha.txt", "alpha.txt")
    val betaDoc = doc("/storage/docs/beta.txt", "beta.txt")
    val gateA = CompletableDeferred<List<IndexedFileMetadata>>()
    val gateB = CompletableDeferred<List<IndexedFileMetadata>>()
    var call = 0
    inventory.onGetAll = {
      call += 1
      if (call == 1) gateA.await() else gateB.await()
    }

    val vm = buildVm(inventory = inventory)
    vm.onQueryChanged("alpha")
    val jobA = launch(start = CoroutineStart.UNDISPATCHED) { vm.submitSearch() }

    vm.onQueryChanged("beta")
    val jobB = launch(start = CoroutineStart.UNDISPATCHED) { vm.submitSearch() }

    gateB.complete(listOf(betaDoc))
    jobB.join()
    assertEquals(listOf("beta.txt"), vm.uiState.value.results.map { it.displayName })

    gateA.complete(listOf(alphaDoc))
    jobA.join()
    assertEquals(
      "Stale search A must not overwrite newer search B",
      listOf("beta.txt"),
      vm.uiState.value.results.map { it.displayName },
    )
    assertFalse(vm.uiState.value.isSearching)
    assertNull(vm.uiState.value.errorMessage)
  }

  @Test
  fun submitSearch_whenStaleSearchFailsAfterNewerSucceeds_errorDoesNotOverwriteNewerResults() =
    runTest(timeout = 10.seconds) {
      val inventory = SuspendingInventoryStore()
      val betaDoc = doc("/storage/docs/beta.txt", "beta.txt")
      val gateA = CompletableDeferred<Unit>()
      val gateB = CompletableDeferred<List<IndexedFileMetadata>>()
      var call = 0
      inventory.onGetAll = {
        call += 1
        if (call == 1) {
          gateA.await()
          throw IllegalStateException("stale search boom")
        } else {
          gateB.await()
        }
      }

      val vm = buildVm(inventory = inventory)
      vm.onQueryChanged("alpha")
      val jobA = launch(start = CoroutineStart.UNDISPATCHED) { vm.submitSearch() }

      vm.onQueryChanged("beta")
      val jobB = launch(start = CoroutineStart.UNDISPATCHED) { vm.submitSearch() }

      gateB.complete(listOf(betaDoc))
      jobB.join()
      assertEquals(listOf("beta.txt"), vm.uiState.value.results.map { it.displayName })

      gateA.complete(Unit)
      jobA.join()
      assertEquals(listOf("beta.txt"), vm.uiState.value.results.map { it.displayName })
      assertNull("Stale failure must not overwrite errorMessage", vm.uiState.value.errorMessage)
      assertFalse(vm.uiState.value.isSearching)
    }

  @Test
  fun submitSearch_whenDeleteEntireIndexRunsWhileSuspended_deletedResultsDoNotRepopulate() =
    runTest(timeout = 10.seconds) {
      val inventory = SuspendingInventoryStore()
      val secretDoc = doc("/storage/docs/secret.txt", "secret.txt")
      val gate = CompletableDeferred<List<IndexedFileMetadata>>()
      inventory.onGetAll = { gate.await() }

      val vm = buildVm(inventory = inventory)
      vm.onQueryChanged("secret")
      val searchJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.submitSearch() }

      vm.deleteEntireIndex()
      assertTrue(vm.uiState.value.results.isEmpty())
      assertFalse(vm.uiState.value.hasSearched)

      gate.complete(listOf(secretDoc))
      searchJob.join()
      assertTrue("Deleted index search must not repopulate results", vm.uiState.value.results.isEmpty())
      assertFalse(vm.uiState.value.hasSearched)
      assertEquals(0, vm.uiState.value.indexedFileCount)
      assertFalse(vm.uiState.value.isSearching)
    }

  @Test
  fun submitSearch_whenAddExcludedFolderRunsWhileSuspended_oldResultIsDiscarded() =
    runTest(timeout = 10.seconds) {
      val inventory = SuspendingInventoryStore()
      val excludedDoc = doc("/storage/private/diary.txt", "diary.txt")
      inventory.map[excludedDoc.canonicalPath] = excludedDoc
      val gate = CompletableDeferred<List<IndexedFileMetadata>>()
      var call = 0
      inventory.onGetAll = {
        call += 1
        if (call == 1) gate.await() else emptyList()
      }

      val vm = buildVm(inventory = inventory)
      vm.onQueryChanged("diary")
      val searchJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.submitSearch() }

      vm.addExcludedFolder("/storage/private")

      gate.complete(listOf(excludedDoc))
      searchJob.join()
      assertTrue("Search started before folder exclusion must not publish excluded file", vm.uiState.value.results.isEmpty())
    }

  @Test
  fun refreshStatus_whenNewerRefreshBFinishesBeforeA_ADoesNotOverwriteB() = runTest(timeout = 10.seconds) {
    val inventory = SuspendingInventoryStore()
    val gateA = CompletableDeferred<List<IndexedFileMetadata>>()
    val gateB = CompletableDeferred<List<IndexedFileMetadata>>()
    var call = 0
    inventory.onCount = {
      call += 1
      if (call == 1) gateA.await().size else gateB.await().size
    }

    val vm = buildVm(inventory = inventory)
    val jobA = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshStatus() }
    val jobB = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshStatus() }

    gateB.complete(listOf(doc("/a.txt", "a.txt"), doc("/b.txt", "b.txt")))
    jobB.join()
    assertEquals(2, vm.uiState.value.indexedFileCount)

    gateA.complete(emptyList())
    jobA.join()
    assertEquals("Older refreshStatus must not overwrite newer indexedFileCount", 2, vm.uiState.value.indexedFileCount)
  }

  @Test
  fun refreshStatus_whenDeleteEntireIndexRunsWhileSuspended_staleCountsDoNotRepopulate() =
    runTest(timeout = 10.seconds) {
      val inventory = SuspendingInventoryStore()
      val gate = CompletableDeferred<List<IndexedFileMetadata>>()
      inventory.onCount = { gate.await().size }

      val vm = buildVm(inventory = inventory)
      val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshStatus() }

      vm.deleteEntireIndex()
      assertEquals(0, vm.uiState.value.indexedFileCount)

      gate.complete(listOf(doc("/old.txt", "old.txt")))
      refreshJob.join()
      assertEquals("Stale refreshStatus must not repopulate deleted counts", 0, vm.uiState.value.indexedFileCount)
    }

  @Test
  fun coroutineCancellation_propagatesAcrossAllSuspendMethodsWithoutUiError() = runTest(timeout = 10.seconds) {
    // 1. submitSearch
    run {
      val inventory = SuspendingInventoryStore().apply {
        onGetAll = { CompletableDeferred<List<IndexedFileMetadata>>().await() }
      }
      val vm = buildVm(inventory = inventory)
      vm.onQueryChanged("alpha")
      var cancelled = false
      val job = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
          vm.submitSearch()
        } catch (e: CancellationException) {
          cancelled = true
          throw e
        }
      }
      job.cancel()
      job.join()
      assertTrue("submitSearch must propagate CancellationException", cancelled)
      assertNull(vm.uiState.value.errorMessage)
    }

    // 2. refreshStatus
    run {
      val control = SuspendingControlStore().apply {
        onGetCheckpoint = { CompletableDeferred<IndexCheckpointRecord?>().await() }
      }
      val vm = buildVm(control = control)
      var cancelled = false
      val job = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
          vm.refreshStatus()
        } catch (e: CancellationException) {
          cancelled = true
          throw e
        }
      }
      job.cancel()
      job.join()
      assertTrue("refreshStatus must propagate CancellationException", cancelled)
      assertNull(vm.uiState.value.errorMessage)
    }

    // 3. startOrResumeIndexing
    run {
      val control = SuspendingControlStore().apply {
        onGetCheckpoint = { CompletableDeferred<IndexCheckpointRecord?>().await() }
      }
      val vm = buildVm(control = control)
      var cancelled = false
      val job = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
          vm.startOrResumeIndexing()
        } catch (e: CancellationException) {
          cancelled = true
          throw e
        }
      }
      job.cancel()
      job.join()
      assertTrue("startOrResumeIndexing must propagate CancellationException", cancelled)
      assertNotEquals(IndexRunStatus.FAILED, vm.uiState.value.indexRunStatus)
      assertNull(vm.uiState.value.errorMessage)
    }

    // 4. addExcludedFolder
    run {
      val control = SuspendingControlStore().apply {
        onAddExcluded = { CompletableDeferred<Unit>().await() }
      }
      val vm = buildVm(control = control)
      var cancelled = false
      val job = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
          vm.addExcludedFolder("/storage/private")
        } catch (e: CancellationException) {
          cancelled = true
          throw e
        }
      }
      job.cancel()
      job.join()
      assertTrue("addExcludedFolder must propagate CancellationException", cancelled)
      assertNull(vm.uiState.value.errorMessage)
    }

    // 5. removeExcludedFolder
    run {
      val control = SuspendingControlStore().apply {
        onRemoveExcluded = { CompletableDeferred<Unit>().await() }
      }
      val vm = buildVm(control = control)
      var cancelled = false
      val job = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
          vm.removeExcludedFolder("/storage/private")
        } catch (e: CancellationException) {
          cancelled = true
          throw e
        }
      }
      job.cancel()
      job.join()
      assertTrue("removeExcludedFolder must propagate CancellationException", cancelled)
      assertNull(vm.uiState.value.errorMessage)
    }

    // 6. deleteEntireIndex
    run {
      val control = SuspendingControlStore().apply {
        onClearCheckpoint = { CompletableDeferred<Unit>().await() }
      }
      val vm = buildVm(control = control)
      var cancelled = false
      val job = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
          vm.deleteEntireIndex()
        } catch (e: CancellationException) {
          cancelled = true
          throw e
        }
      }
      job.cancel()
      job.join()
      assertTrue("deleteEntireIndex must propagate CancellationException", cancelled)
      assertNull(vm.uiState.value.errorMessage)
    }
  }

  @Test
  fun submitSearch_whenQueryChangesWithoutResubmitting_oldResultsAreDiscarded() = runTest(timeout = 10.seconds) {
    val inventory = SuspendingInventoryStore()
    val gate = CompletableDeferred<List<IndexedFileMetadata>>()
    inventory.onGetAll = { gate.await() }
    val vm = buildVm(inventory = inventory)
    vm.onQueryChanged("alpha")
    val searchJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.submitSearch() }

    vm.onQueryChanged("beta")
    gate.complete(listOf(doc("/alpha.txt", "alpha.txt")))
    searchJob.join()

    assertTrue(vm.uiState.value.results.isEmpty())
    assertFalse(vm.uiState.value.isSearching)
    assertFalse(vm.uiState.value.hasSearched)
  }

  @Test
  fun submitSearch_whenCancelled_clearsSearchingState() = runTest(timeout = 10.seconds) {
    val inventory = SuspendingInventoryStore().apply {
      onGetAll = { CompletableDeferred<List<IndexedFileMetadata>>().await() }
    }
    val vm = buildVm(inventory = inventory)
    vm.onQueryChanged("alpha")
    val searchJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.submitSearch() }

    assertTrue(vm.uiState.value.isSearching)
    searchJob.cancel()
    searchJob.join()

    assertFalse(vm.uiState.value.isSearching)
  }

  @Test
  fun addExcludedFolder_whenCancelledDuringPurge_invalidatesInFlightSearch() = runTest(timeout = 10.seconds) {
    val inventory = SuspendingInventoryStore()
    val excludedDoc = doc("/storage/private/diary.txt", "diary.txt")
    inventory.map[excludedDoc.canonicalPath] = excludedDoc
    val searchGate = CompletableDeferred<List<IndexedFileMetadata>>()
    val purgeEntered = CompletableDeferred<Unit>()
    val purgeGate = CompletableDeferred<List<IndexedFileMetadata>>()
    var getAllCalls = 0
    inventory.onGetAll = {
      getAllCalls += 1
      if (getAllCalls == 1) searchGate.await() else {
        purgeEntered.complete(Unit)
        purgeGate.await()
      }
    }
    val vm = buildVm(inventory = inventory)
    vm.onQueryChanged("diary")
    val searchJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.submitSearch() }
    val exclusionJob = launch(start = CoroutineStart.UNDISPATCHED) {
      vm.addExcludedFolder("/storage/private")
    }
    purgeEntered.await()
    exclusionJob.cancel()
    purgeGate.complete(inventory.map.values.toList())
    exclusionJob.join()

    searchGate.complete(listOf(excludedDoc))
    searchJob.join()

    assertTrue(inventory.map.isEmpty())
    assertTrue(vm.uiState.value.results.isEmpty())
    assertFalse(vm.uiState.value.isSearching)
  }

  @Test
  fun deleteEntireIndex_waitsForActiveIndexRun_andRemainsEmpty() = runTest(timeout = 10.seconds) {
    val inventory = SuspendingInventoryStore()
    val commitEntered = CompletableDeferred<Unit>()
    val releaseCommit = CompletableDeferred<Unit>()
    val indexedDoc = doc("/storage/docs/indexed.txt", "indexed.txt")
    val vm = buildVm(
      inventory = inventory,
      enumerator = FileInventoryEnumerator { _, _ ->
        InventoryEnumerationResult(listOf(indexedDoc), emptyList(), setOf("primary"))
      },
      onFileIndexed = {
        commitEntered.complete(Unit)
        releaseCommit.await()
      },
    )

    val indexingJob = launch { vm.startOrResumeIndexing() }
    commitEntered.await()
    val deletionJob = launch { vm.deleteEntireIndex() }
    kotlinx.coroutines.yield()
    assertFalse("Index deletion must wait for the active index transaction", deletionJob.isCompleted)

    releaseCommit.complete(Unit)
    indexingJob.join()
    deletionJob.join()

    assertTrue("Deletion must run after indexing and leave no records", inventory.map.isEmpty())
    assertEquals(0, vm.uiState.value.indexedFileCount)
    assertTrue(vm.uiState.value.results.isEmpty())
  }

  @Test
  fun currentValidSearch_publishesResultsNormally() = runTest(timeout = 10.seconds) {
    val inventory = SuspendingInventoryStore()
    val alphaDoc = doc("/storage/docs/alpha.txt", "alpha.txt")
    inventory.map[alphaDoc.canonicalPath] = alphaDoc
    val vm = buildVm(inventory = inventory)

    vm.onQueryChanged("alpha")
    vm.submitSearch()

    assertEquals(listOf("alpha.txt"), vm.uiState.value.results.map { it.displayName })
    assertTrue(vm.uiState.value.hasSearched)
    assertFalse(vm.uiState.value.isSearching)
    assertNull(vm.uiState.value.errorMessage)
  }

  @Test
  fun addExcludedFolder_clearsPreviouslyDisplayedResultsEvenIfRefreshFails() = runTest(timeout = 10.seconds) {
    val inventory = SuspendingInventoryStore()
    val privateDoc = doc("/storage/private/diary.txt", "diary.txt")
    inventory.map[privateDoc.canonicalPath] = privateDoc
    val control = SuspendingControlStore()
    var failCheckpointRead = false
    control.onGetCheckpoint = {
      if (failCheckpointRead) throw IllegalStateException("transient status read error")
      control.checkpoint
    }

    val vm = buildVm(inventory = inventory, control = control)
    vm.onQueryChanged("diary")
    vm.submitSearch()
    assertEquals(listOf("diary.txt"), vm.uiState.value.results.map { it.displayName })
    assertTrue(vm.uiState.value.hasSearched)

    failCheckpointRead = true
    vm.addExcludedFolder("/storage/private")

    assertTrue("Already-displayed excluded result must be cleared immediately", vm.uiState.value.results.isEmpty())
    assertFalse(vm.uiState.value.hasSearched)
    assertFalse(vm.uiState.value.isSearching)
  }
}
