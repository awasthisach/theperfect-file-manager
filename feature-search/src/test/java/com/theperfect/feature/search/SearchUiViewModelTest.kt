package com.theperfect.feature.search

import com.theperfect.core.model.search.AllFilesAccessGate
import com.theperfect.core.model.search.AllFilesAccessStatus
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
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.InventoryEnumerationResult
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.search.SearchMatchType
import com.theperfect.core.model.search.SearchReadinessState
import com.theperfect.core.model.search.SkippedFileRecord
import com.theperfect.core.model.search.IndexSkipReason
import com.theperfect.core.model.search.TextEmbeddingProvider
import com.theperfect.core.search.LicenseGatedTextEmbeddingProvider
import com.theperfect.core.search.LocalFileSearchCoordinator
import com.theperfect.core.search.ResumableIndexController
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase S4 ViewModel & OD-12 honesty tests using fake stores and deterministic providers.
 * Note: Compose UI rendering tests require Robolectric/device runner and remain NOT VERIFIED;
 * these JVM tests verify every UI state transition, empty state, error path, and disabled gate.
 */
class SearchUiViewModelTest {

  private class FakeInventoryStore(
    var failReads: Boolean = false,
  ) : FileInventoryStore {
    val map = linkedMapOf<String, IndexedFileMetadata>()
    private val flow = MutableStateFlow<List<IndexedFileMetadata>>(emptyList())
    override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> = flow
    override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> {
      if (failReads) throw IllegalStateException("Simulated index read error")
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

  private val basePolicy = IndexScanPolicy(
    vaultRootPaths = setOf("/data/user/0/com.theperfectfilemanager/files/vault"),
  )

  private fun buildHarness(
    inventory: FakeInventoryStore = FakeInventoryStore(),
    ocr: FakeOcrStore = FakeOcrStore(),
    embeddings: FakeEmbeddingStore = FakeEmbeddingStore(),
    control: FakeControlStore = FakeControlStore(),
    textProvider: TextEmbeddingProvider = LicenseGatedTextEmbeddingProvider(),
    discoveredFiles: List<IndexedFileMetadata> = emptyList(),
    skippedFiles: List<SkippedFileRecord> = emptyList(),
    health: () -> DeviceIndexingConditions = {
      DeviceIndexingConditions(batteryPercent = 90, isCharging = true, isThermalThrottled = false)
    },
    isIndexStoreWired: Boolean = false,
    allFilesAccessGate: AllFilesAccessGate = AllFilesAccessGate { AllFilesAccessStatus.GRANTED },
    enumerateCalls: AtomicInteger? = null,
  ): SearchUiViewModel {
    val coordinator = LocalFileSearchCoordinator(
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      textProvider = textProvider,
    )
    val controller = ResumableIndexController(
      enumerator = FileInventoryEnumerator { policy, _ ->
        enumerateCalls?.incrementAndGet()
        val filtered = discoveredFiles.filter { f ->
          policy.excludedFolderPaths.none { ex -> f.canonicalPath.startsWith("$ex/") }
        }
        InventoryEnumerationResult(filtered, skippedFiles, setOf("primary"))
      },
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      indexControlStore = control,
      deviceHealthProvider = DeviceHealthProvider { health() },
    )
    return SearchUiViewModel(
      searchCoordinator = coordinator,
      indexController = controller,
      indexControlStore = control,
      basePolicyProvider = { basePolicy },
      clockEpochMs = { 10_000L },
      isIndexStoreWired = isIndexStoreWired,
      allFilesAccessGate = allFilesAccessGate,
    )
  }

  @Test
  fun licenseUnverifiedStop_disablesSemanticButtonAndReportsNotSupportedWhenForced() = runTest {
    val vm = buildHarness()
    val initial = vm.uiState.value
    assertFalse("Semantic toggle must be disabled without S-3 verified model", initial.isSemanticSearchEnabled)
    assertEquals(EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP, initial.modelReadiness)
    assertEquals(EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP, initial.semanticDisabledReasonCode)

    vm.setSemanticMode(true)
    val afterAttempt = vm.uiState.value
    assertFalse("Semantic mode must stay false when license is unverified", afterAttempt.useSemanticMode)
    assertEquals(SearchReadinessState.NOT_SUPPORTED, afterAttempt.readinessState)
  }

  @Test
  fun defaultConstructor_defaultsIsIndexStoreWiredToFalse() = runTest {
    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embeddings = FakeEmbeddingStore()
    val control = FakeControlStore()
    val coordinator = LocalFileSearchCoordinator(
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      textProvider = LicenseGatedTextEmbeddingProvider(),
    )
    val controller = ResumableIndexController(
      enumerator = FileInventoryEnumerator { _, _ ->
        InventoryEnumerationResult(emptyList(), emptyList(), setOf("primary"))
      },
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      indexControlStore = control,
      deviceHealthProvider = DeviceHealthProvider {
        DeviceIndexingConditions(batteryPercent = 90, isCharging = true, isThermalThrottled = false)
      },
    )

    val defaultState = SearchUiState()
    assertFalse("SearchUiState must default isIndexStoreWired to false", defaultState.isIndexStoreWired)

    val vm = SearchUiViewModel(
      searchCoordinator = coordinator,
      indexController = controller,
      indexControlStore = control,
      basePolicyProvider = { basePolicy },
    )
    val initial = vm.uiState.value
    assertFalse("SearchUiViewModel must default isIndexStoreWired to false", initial.isIndexStoreWired)
    assertFalse("Start/Resume must be disabled by default", initial.isStartOrResumeEnabled)
    assertFalse("Pause must be disabled by default", initial.isPauseEnabled)

    vm.startOrResumeIndexing()
    assertEquals(IndexRunStatus.IDLE, vm.uiState.value.indexRunStatus)
    vm.requestPauseIndexing()
    assertEquals(IndexRunStatus.IDLE, vm.uiState.value.indexRunStatus)
    assertEquals(IndexPauseReason.NONE, vm.uiState.value.pauseReason)
  }

  @Test
  fun indexControls_disabledWithoutStore_andEnabledWithFakeStore() = runTest {
    val unwiredVm = buildHarness(isIndexStoreWired = false)
    val unwiredInitial = unwiredVm.uiState.value
    assertFalse("isIndexStoreWired must be false when no store is wired", unwiredInitial.isIndexStoreWired)
    assertFalse("Start/Resume must be disabled when no store is wired", unwiredInitial.isStartOrResumeEnabled)
    assertFalse("Pause must be disabled when no store is wired", unwiredInitial.isPauseEnabled)

    unwiredVm.startOrResumeIndexing()
    assertEquals(IndexRunStatus.IDLE, unwiredVm.uiState.value.indexRunStatus)
    assertFalse(unwiredVm.uiState.value.isPauseEnabled)

    unwiredVm.requestPauseIndexing()
    assertEquals(IndexRunStatus.IDLE, unwiredVm.uiState.value.indexRunStatus)
    assertEquals(IndexPauseReason.NONE, unwiredVm.uiState.value.pauseReason)

    val control = FakeControlStore()
    val wiredVm = buildHarness(control = control, isIndexStoreWired = true)
    assertTrue("isIndexStoreWired must be true with fake store", wiredVm.uiState.value.isIndexStoreWired)
    assertTrue("Start/Resume must be enabled with fake store", wiredVm.uiState.value.isStartOrResumeEnabled)
    assertFalse("Pause stays disabled while idle", wiredVm.uiState.value.isPauseEnabled)

    control.saveCheckpoint(
      IndexCheckpointRecord(
        status = IndexRunStatus.RUNNING,
        pauseReason = IndexPauseReason.NONE,
        lastProcessedCanonicalPath = "/storage/primary/DCIM/a.png",
        processedFilesCount = 1,
        totalFilesCount = 3,
        skippedFilesCount = 0,
        updatedAtEpochMs = 9500,
      )
    )
    wiredVm.refreshStatus()
    assertTrue("Pause must be enabled when fake store is actively running", wiredVm.uiState.value.isPauseEnabled)
  }

  @Test
  fun honestReadinessStates_coverIndexingReadyPartiallyReadyAndBatteryPause() = runTest {
    val inventory = FakeInventoryStore()
    val control = FakeControlStore()
    val files = listOf(
      IndexedFileMetadata(
        canonicalPath = "/storage/primary/DCIM/receipt.png",
        volumeId = "primary",
        displayName = "receipt.png",
        mimeType = "image/png",
        mediaType = IndexableMediaType.IMAGE,
        sizeBytes = 2048,
        lastModifiedEpochMs = 1000,
        indexedAtEpochMs = 2000,
      )
    )
    var battery = 10
    var charging = false
    val vm = buildHarness(
      inventory = inventory,
      control = control,
      discoveredFiles = files,
      skippedFiles = listOf(SkippedFileRecord("/storage/primary/big.pdf", IndexSkipReason.EXCEEDS_SIZE_LIMIT)),
      health = { DeviceIndexingConditions(batteryPercent = battery, isCharging = charging, isThermalThrottled = false) },
      isIndexStoreWired = true,
    )

    // 1. Simulated RUNNING checkpoint -> INDEXING state with file progress.
    control.saveCheckpoint(
      IndexCheckpointRecord(
        status = IndexRunStatus.RUNNING,
        pauseReason = IndexPauseReason.NONE,
        lastProcessedCanonicalPath = "/storage/primary/DCIM/receipt.png",
        processedFilesCount = 1,
        totalFilesCount = 5,
        skippedFilesCount = 0,
        updatedAtEpochMs = 9000,
      )
    )
    vm.refreshStatus()
    assertEquals(SearchReadinessState.INDEXING, vm.uiState.value.readinessState)
    assertEquals(1, vm.uiState.value.processedFilesCount)
    assertEquals(5, vm.uiState.value.totalFilesCount)

    // 2. Low battery pause -> PAUSED + LOW_BATTERY + PARTIALLY_READY.
    control.clearCheckpoint()
    vm.startOrResumeIndexing()
    assertEquals(IndexRunStatus.PAUSED, vm.uiState.value.indexRunStatus)
    assertEquals(IndexPauseReason.LOW_BATTERY, vm.uiState.value.pauseReason)
    assertEquals(SearchReadinessState.PARTIALLY_READY, vm.uiState.value.readinessState)

    // 3. Charging resumes and completes -> PARTIALLY_READY because 1 file exceeded size cap.
    charging = true
    battery = 50
    vm.startOrResumeIndexing()
    assertEquals(IndexRunStatus.COMPLETED, vm.uiState.value.indexRunStatus)
    assertEquals(IndexPauseReason.NONE, vm.uiState.value.pauseReason)
    assertEquals(1, vm.uiState.value.indexedFileCount)
    assertEquals(1, vm.uiState.value.skippedFileCount)
    assertEquals(SearchReadinessState.PARTIALLY_READY, vm.uiState.value.readinessState)
  }

  @Test
  fun search_returnsFilenameAndOcrHitsHandlesEmptyAndExcludesVault() = runTest {
    val inventory = FakeInventoryStore()
    val ocr = FakeOcrStore()
    val embeddings = FakeEmbeddingStore()
    val control = FakeControlStore()

    val fileA = IndexedFileMetadata(
      canonicalPath = "/storage/primary/Docs/tax_2026.pdf",
      volumeId = "primary",
      displayName = "tax_2026.pdf",
      mimeType = "application/pdf",
      mediaType = IndexableMediaType.PDF,
      sizeBytes = 4096,
      lastModifiedEpochMs = 1000,
      indexedAtEpochMs = 2000,
    )
    val fileB = IndexedFileMetadata(
      canonicalPath = "/storage/primary/DCIM/scan_01.png",
      volumeId = "primary",
      displayName = "scan_01.png",
      mimeType = "image/png",
      mediaType = IndexableMediaType.IMAGE,
      sizeBytes = 2048,
      lastModifiedEpochMs = 1000,
      indexedAtEpochMs = 2000,
    )
    val vaultFile = IndexedFileMetadata(
      canonicalPath = "/data/user/0/com.theperfectfilemanager/files/vault/tax_secret.pdf",
      volumeId = "internal",
      displayName = "tax_secret.pdf",
      mimeType = "application/pdf",
      mediaType = IndexableMediaType.PDF,
      sizeBytes = 1024,
      lastModifiedEpochMs = 1000,
      indexedAtEpochMs = 2000,
    )
    listOf(fileA, fileB, vaultFile).forEach { inventory.upsertFile(it) }
    ocr.upsertOcrRecord(
      OcrTextRecord(
        canonicalPath = fileB.canonicalPath,
        sourceSizeBytes = 2048,
        sourceLastModifiedEpochMs = 1000,
        status = OcrReadinessState.READY,
        extractedText = "रसीद संख्या 108 electricity bill",
        detectedScripts = setOf(OcrScript.DEVANAGARI, OcrScript.LATIN),
        pagesProcessed = 1,
        pagesTotal = 1,
        updatedAtEpochMs = 2100,
      )
    )

    val vm = buildHarness(
      inventory = inventory,
      ocr = ocr,
      embeddings = embeddings,
      control = control,
    )

    // Filename query excludes vault file.
    vm.onQueryChanged("tax")
    vm.submitSearch()
    assertEquals(SearchReadinessState.READY, vm.uiState.value.readinessState)
    assertEquals(1, vm.uiState.value.results.size)
    assertEquals(SearchMatchType.FILENAME, vm.uiState.value.results.first().matchType)
    assertEquals(fileA.canonicalPath, vm.uiState.value.results.first().canonicalPath)

    // Devanagari OCR query matches scan_01.png.
    vm.onQueryChanged("रसीद")
    vm.submitSearch()
    assertEquals(1, vm.uiState.value.results.size)
    assertEquals(SearchMatchType.OCR_TEXT, vm.uiState.value.results.first().matchType)
    assertEquals(fileB.canonicalPath, vm.uiState.value.results.first().canonicalPath)

    // Unmatched query -> empty result state, zero error.
    vm.onQueryChanged("nonexistent_xyz_token")
    vm.submitSearch()
    assertTrue(vm.uiState.value.hasSearched)
    assertTrue(vm.uiState.value.results.isEmpty())
    assertNull(vm.uiState.value.errorMessage)

    // One-click delete index clears everything cleanly.
    vm.deleteEntireIndex()
    assertEquals(0, vm.uiState.value.indexedFileCount)
    assertTrue(inventory.getAllIndexedFiles().isEmpty())
    assertTrue(ocr.getAllOcrRecords().isEmpty())
  }

  @Test
  fun errorPath_surfacesReadableErrorAndClearsSearchingFlag() = runTest {
    val failingInventory = FakeInventoryStore(failReads = true)
    val vm = buildHarness(inventory = failingInventory)

    vm.onQueryChanged("receipt")
    vm.submitSearch()

    val state = vm.uiState.value
    assertFalse(state.isSearching)
    assertTrue(state.hasSearched)
    assertTrue(state.results.isEmpty())
    assertNotNull("Expected error message on store failure", state.errorMessage)
    assertTrue(state.errorMessage!!.contains("Simulated index read error"))
  }

  @Test
  fun permissionGate_blocksIndexingWhenNotGranted_andAllowsWhenGranted() = runTest {
    var gateStatus = AllFilesAccessStatus.REQUIRED
    val fakeGate = AllFilesAccessGate { gateStatus }
    val enumerateCalls = AtomicInteger(0)
    val inventory = FakeInventoryStore()
    val sampleFile = IndexedFileMetadata(
      canonicalPath = "/storage/emulated/0/Documents/report.pdf",
      volumeId = "primary",
      displayName = "report.pdf",
      mimeType = "application/pdf",
      mediaType = IndexableMediaType.PDF,
      sizeBytes = 1024,
      lastModifiedEpochMs = 1000,
      indexedAtEpochMs = 2000,
    )

    val vm = buildHarness(
      inventory = inventory,
      discoveredFiles = listOf(sampleFile),
      isIndexStoreWired = true,
      allFilesAccessGate = fakeGate,
      enumerateCalls = enumerateCalls,
    )

    // 1. Permission REQUIRED -> indexing blocked and Start/Resume disabled.
    assertEquals(AllFilesAccessStatus.REQUIRED, vm.uiState.value.allFilesAccessStatus)
    assertTrue(vm.uiState.value.requiresAllFilesAccessPermission)
    assertFalse(vm.uiState.value.isStartOrResumeEnabled)
    vm.startOrResumeIndexing()
    assertEquals(0, enumerateCalls.get())
    assertEquals(IndexRunStatus.IDLE, vm.uiState.value.indexRunStatus)
    assertTrue(inventory.getAllIndexedFiles().isEmpty())

    // 2. API 26-29 NOT_SUPPORTED -> indexing still blocked.
    gateStatus = AllFilesAccessStatus.NOT_SUPPORTED
    assertEquals(AllFilesAccessStatus.NOT_SUPPORTED, vm.refreshAllFilesAccessStatus())
    assertTrue(vm.uiState.value.requiresAllFilesAccessPermission)
    assertFalse(vm.uiState.value.isStartOrResumeEnabled)
    vm.startOrResumeIndexing()
    assertEquals(0, enumerateCalls.get())
    assertEquals(IndexRunStatus.IDLE, vm.uiState.value.indexRunStatus)

    // 3. Permission GRANTED -> indexing runs and completes.
    gateStatus = AllFilesAccessStatus.GRANTED
    assertEquals(AllFilesAccessStatus.GRANTED, vm.refreshAllFilesAccessStatus())
    assertFalse(vm.uiState.value.requiresAllFilesAccessPermission)
    assertTrue(vm.uiState.value.isStartOrResumeEnabled)
    vm.startOrResumeIndexing()
    assertEquals(1, enumerateCalls.get())
    assertEquals(IndexRunStatus.COMPLETED, vm.uiState.value.indexRunStatus)
    assertEquals(1, vm.uiState.value.indexedFileCount)
    assertEquals(1, inventory.getAllIndexedFiles().size)
  }

  @Test
  fun permissionRevocation_clearsPreviouslyVisibleResultsAndBlocksFurtherSearch() = runTest {
    var gateStatus = AllFilesAccessStatus.GRANTED
    val inventory = FakeInventoryStore()
    val file = IndexedFileMetadata(
      canonicalPath = "/storage/emulated/0/Documents/private-report.pdf",
      volumeId = "primary",
      displayName = "private-report.pdf",
      mimeType = "application/pdf",
      mediaType = IndexableMediaType.PDF,
      sizeBytes = 1024,
      lastModifiedEpochMs = 1000,
      indexedAtEpochMs = 2000,
    )
    inventory.upsertFile(file)
    val vm = buildHarness(
      inventory = inventory,
      allFilesAccessGate = AllFilesAccessGate { gateStatus },
    )

    vm.onQueryChanged("private")
    vm.submitSearch()
    assertEquals(1, vm.uiState.value.results.size)
    assertTrue(vm.uiState.value.hasSearched)

    gateStatus = AllFilesAccessStatus.REQUIRED
    vm.refreshAllFilesAccessStatus()
    assertTrue("Revoking access must immediately clear visible indexed paths", vm.uiState.value.results.isEmpty())
    assertFalse("Revoking access must invalidate the previous search state", vm.uiState.value.hasSearched)

    vm.submitSearch()
    assertTrue("Search must not read retained index data without All-Files Access", vm.uiState.value.results.isEmpty())
    assertFalse(vm.uiState.value.hasSearched)
    assertFalse(vm.uiState.value.isSearching)
  }

  @Test
  fun staticCheck_featureSearchStringsAndUi_containNoProhibitedOd12Claims() {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val root = if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
    val featureSearchMain = File(root, "feature-search/src/main")
    assertTrue("feature-search/src/main must exist", featureSearchMain.exists())

    val forbiddenPhrases = listOf(
      "ai search",
      "neural search",
      "full ocr body search",
    )

    val files = featureSearchMain.walkTopDown()
      .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
      .toList()
    assertTrue("Expected production files in feature-search/src/main", files.size >= 3)

    for (file in files) {
      val content = file.readText().lowercase()
      for (phrase in forbiddenPhrases) {
        assertFalse(
          "Prohibited OD-12 claim '$phrase' found in ${file.path}",
          content.contains(phrase),
        )
      }
    }
  }
  @Test
  fun staticCheck_readinessMessagesUseQuantityAwarePluralResources() {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val root = if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
    val strings = File(root, "feature-search/src/main/res/values/strings.xml").readText()
    val screen = File(
      root,
      "feature-search/src/main/java/com/theperfect/feature/search/SearchScreen.kt",
    ).readText()

    val pluralNames = listOf(
      "search_readiness_indexing",
      "search_readiness_ready",
      "search_readiness_partially_ready",
    )
    for (name in pluralNames) {
      assertTrue("Missing plural resource: $name", strings.contains("<plurals name=\"$name\">"))
      assertTrue("$name must define singular quantity", strings.contains("<item quantity=\"one\">"))
      assertTrue("$name must define other quantity", strings.contains("<item quantity=\"other\">"))
      assertTrue("UI must use pluralStringResource for $name", screen.contains("R.plurals.$name") && screen.contains("pluralStringResource("))
      assertFalse("UI must not format $name with stringResource", screen.contains("R.string.$name"))
    }
  }

}
