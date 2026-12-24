package com.theperfect.feature.browser

import com.theperfect.core.model.browser.BrowserAccessMode
import com.theperfect.core.model.browser.BrowserEntry
import com.theperfect.core.model.browser.BrowserSource
import com.theperfect.core.model.browser.DirectDirectoryBrowser
import com.theperfect.core.model.browser.SafTreeBrowser
import com.theperfect.core.model.browser.SafTreeGrant
import com.theperfect.core.model.search.StorageVolumeDescriptor
import com.theperfect.core.model.search.StorageVolumeKind
import com.theperfect.core.model.search.StorageVolumeProvider
import com.theperfect.core.storage.browser.FileSafTreeGrantStore
import com.theperfect.core.storage.permission.AndroidAllFilesAccessGate
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserUiViewModelConcurrencyTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class ManualQueueDispatcher(
    private val runCurrent: () -> Unit,
  ) : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
      queue.addLast(block)
    }

    fun runNext(): Boolean {
      val next = queue.pollFirst() ?: return false
      next.run()
      runCurrent()
      return true
    }

    fun runLast(): Boolean {
      val next = queue.pollLast() ?: return false
      next.run()
      runCurrent()
      return true
    }

    fun runAll() {
      while (runNext()) {
        // drain queue
      }
    }
  }

  private fun safEntry(treeUri: String, name: String): BrowserEntry = BrowserEntry(
    id = "$treeUri/document/$name",
    displayName = name,
    isDirectory = false,
    mimeType = "text/plain",
    sizeBytes = 10L,
    lastModifiedEpochMs = 1_000L,
    source = BrowserSource.SAF_TREE,
    pathOrUri = "$treeUri/document/$name",
    treeUriString = treeUri,
    documentId = "doc:$name",
  )

  private fun directEntry(path: String, name: String): BrowserEntry = BrowserEntry(
    id = "$path/$name",
    displayName = name,
    isDirectory = false,
    mimeType = "text/plain",
    sizeBytes = 10L,
    lastModifiedEpochMs = 1_000L,
    source = BrowserSource.DIRECT_VOLUME,
    pathOrUri = "$path/$name",
  )

  @Test
  fun safListing_whenPermissionRevokedWhileSuspended_doesNotPublishStaleEntries() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_revoke"), "saf_grants.properties")
    val grantStore = FileSafTreeGrantStore(grantsFile)
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3ADocsA"
    val grantA = SafTreeGrant(treeA, "DocsA", 1_000L)
    grantStore.saveGrant(grantA)
    var grantActive = true

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String = "rootA"
        override fun resolveTreeLabel(treeUriString: String): String = "DocsA"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
          listOf(safEntry(treeA, "secret-after-revoke.txt"))
        override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> =
          if (grantActive) savedGrants else emptyList()
      },
      safTreeGrantStore = grantStore,
      ioDispatcher = io,
    )

    val listJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantA) }
    assertTrue(io.runNext()) // resolveRootDocumentId(A) -> queues listChildDocuments(A)

    grantActive = false
    val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshAccessStatus() }
    assertTrue(io.runLast()) // reconcilePersistedGrantUris returns emptyList
    assertTrue(refreshJob.isCompleted)
    assertTrue(vm.uiState.value.safGrants.isEmpty())
    assertTrue(vm.uiState.value.entries.isEmpty())
    assertNull(vm.uiState.value.activeSafTreeUri)

    io.runAll() // queued listChildDocuments(A) completes
    assertTrue(listJob.isCompleted)

    assertTrue("Revoked SAF listing must not publish stale entries", vm.uiState.value.entries.isEmpty())
    assertNull(vm.uiState.value.activeSafTreeUri)
    assertTrue(vm.uiState.value.breadcrumbs.isEmpty())
    assertFalse(vm.uiState.value.isLoading)
    assertNull(vm.uiState.value.errorMessage)
  }

  @Test
  fun safListing_whenNewerRequestBStartsBeforeACompletes_ADoesNotOverwriteB() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_order_saf"), "saf_grants.properties")
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3AA"
    val treeB = "content://com.android.externalstorage.documents/tree/primary%3AB"
    val grantA = SafTreeGrant(treeA, "FolderA", 1_000L)
    val grantB = SafTreeGrant(treeB, "FolderB", 2_000L)

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String =
          if (treeUriString == treeA) "rootA" else "rootB"
        override fun resolveTreeLabel(treeUriString: String): String =
          if (treeUriString == treeA) "FolderA" else "FolderB"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
          if (treeUriString == treeA) listOf(safEntry(treeA, "stale-a.txt")) else listOf(safEntry(treeB, "fresh-b.txt"))
      },
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
      ioDispatcher = io,
    )

    val jobA = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantA) }
    assertTrue(io.runNext()) // resolve rootA -> queues listA at head

    val jobB = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantB) }
    assertTrue(io.runLast()) // resolve rootB -> queues listB at tail
    assertTrue(io.runLast()) // listB completes FIRST
    assertTrue(jobB.isCompleted)
    assertEquals(listOf("fresh-b.txt"), vm.uiState.value.entries.map { it.displayName })
    assertEquals(treeB, vm.uiState.value.activeSafTreeUri)

    io.runAll() // stale listA completes LAST
    assertTrue(jobA.isCompleted)

    assertEquals(listOf("fresh-b.txt"), vm.uiState.value.entries.map { it.displayName })
    assertEquals(treeB, vm.uiState.value.activeSafTreeUri)
    assertEquals(listOf("FolderB"), vm.uiState.value.breadcrumbs.map { it.label })
    assertFalse(vm.uiState.value.isLoading)
    assertNull(vm.uiState.value.errorMessage)
  }

  @Test
  fun directListing_whenNewerRequestBStartsBeforeACompletes_ADoesNotOverwriteB() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_order_direct"), "saf_grants.properties")
    val volA = StorageVolumeDescriptor("VolA", "/storage/volA", StorageVolumeKind.INTERNAL, true)
    val volB = StorageVolumeDescriptor("VolB", "/storage/volB", StorageVolumeKind.INTERNAL, true)

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 33 }, externalStorageManagerCheck = { true }),
      storageVolumeProvider = StorageVolumeProvider { listOf(volA, volB) },
      directDirectoryBrowser = DirectDirectoryBrowser { path, _ ->
        if (path == volA.rootCanonicalPath) listOf(directEntry(path, "stale-a.txt"))
        else listOf(directEntry(path, "fresh-b.txt"))
      },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String? = null
        override fun resolveTreeLabel(treeUriString: String): String = ""
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> = emptyList()
      },
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
      ioDispatcher = io,
    )

    val jobA = launch(start = CoroutineStart.UNDISPATCHED) { vm.openVolume(volA) }
    val jobB = launch(start = CoroutineStart.UNDISPATCHED) { vm.openVolume(volB) }
    assertTrue(io.runLast()) // complete B first
    assertTrue(jobB.isCompleted)
    assertEquals(listOf("fresh-b.txt"), vm.uiState.value.entries.map { it.displayName })

    io.runAll() // complete stale A
    assertTrue(jobA.isCompleted)
    assertEquals(listOf("fresh-b.txt"), vm.uiState.value.entries.map { it.displayName })
    assertEquals(listOf("VolB"), vm.uiState.value.breadcrumbs.map { it.label })
  }

  @Test
  fun accessRefresh_whileDirectListingSuspended_discardsOldResult() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_refresh_direct"), "saf_grants.properties")
    var granted = true
    val vol = StorageVolumeDescriptor("Primary", "/storage/primary", StorageVolumeKind.INTERNAL, true)

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 33 }, externalStorageManagerCheck = { granted }),
      storageVolumeProvider = StorageVolumeProvider { if (granted) listOf(vol) else emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { path, _ ->
        listOf(directEntry(path, "should-not-appear.txt"))
      },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String? = null
        override fun resolveTreeLabel(treeUriString: String): String = ""
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> = emptyList()
      },
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
      ioDispatcher = io,
    )

    val listJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.openVolume(vol) }
    granted = false
    vm.refreshAccessStatus()
    assertEquals(BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED, vm.uiState.value.accessMode)
    assertTrue(vm.uiState.value.entries.isEmpty())

    io.runAll()
    assertTrue(listJob.isCompleted)

    assertEquals(BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED, vm.uiState.value.accessMode)
    assertTrue(vm.uiState.value.entries.isEmpty())
    assertTrue(vm.uiState.value.breadcrumbs.isEmpty())
    assertFalse(vm.uiState.value.isLoading)
    assertNull(vm.uiState.value.errorMessage)
  }

  @Test
  fun staleRequestFailure_afterNewerRequestSucceeds_doesNotOverwriteNewerUiState() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_stale_err"), "saf_grants.properties")
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3AA"
    val treeB = "content://com.android.externalstorage.documents/tree/primary%3AB"
    val grantA = SafTreeGrant(treeA, "FolderA", 1_000L)
    val grantB = SafTreeGrant(treeB, "FolderB", 2_000L)

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String =
          if (treeUriString == treeA) "rootA" else "rootB"
        override fun resolveTreeLabel(treeUriString: String): String =
          if (treeUriString == treeA) "FolderA" else "FolderB"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
          if (treeUriString == treeA) error("stale boom") else listOf(safEntry(treeB, "good-b.txt"))
      },
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
      ioDispatcher = io,
    )

    val jobA = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantA) }
    assertTrue(io.runNext()) // resolve rootA -> queues failing listA

    val jobB = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantB) }
    assertTrue(io.runLast()) // resolve rootB
    assertTrue(io.runLast()) // listB succeeds
    assertTrue(jobB.isCompleted)
    assertEquals(listOf("good-b.txt"), vm.uiState.value.entries.map { it.displayName })
    assertNull(vm.uiState.value.errorMessage)

    io.runAll() // stale listA throws "stale boom"
    assertTrue(jobA.isCompleted)

    assertEquals(listOf("good-b.txt"), vm.uiState.value.entries.map { it.displayName })
    assertEquals(treeB, vm.uiState.value.activeSafTreeUri)
    assertFalse(vm.uiState.value.isLoading)
    assertNull("Stale failure must not overwrite current errorMessage", vm.uiState.value.errorMessage)
  }

  @Test
  fun removeSafGrant_invalidatesPendingListingForRemovedGrant() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_remove_grant"), "saf_grants.properties")
    val grantStore = FileSafTreeGrantStore(grantsFile)
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3ARemoved"
    val grantA = SafTreeGrant(treeA, "Removed", 1_000L)
    grantStore.saveGrant(grantA)

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String = "rootA"
        override fun resolveTreeLabel(treeUriString: String): String = "Removed"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
          listOf(safEntry(treeA, "removed.txt"))
      },
      safTreeGrantStore = grantStore,
      ioDispatcher = io,
    )

    val listJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantA) }
    assertTrue(io.runNext()) // resolve rootA -> listA queued

    val removeJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.removeSafGrant(treeA) }
    assertTrue(io.runLast()) // removeGrant
    assertTrue(io.runLast()) // readGrants
    assertTrue(removeJob.isCompleted)
    assertTrue(vm.uiState.value.safGrants.isEmpty())

    io.runAll() // stale listA finishes
    assertTrue(listJob.isCompleted)

    assertTrue("Removed grant must not populate entries after completion", vm.uiState.value.entries.isEmpty())
    assertNull(vm.uiState.value.activeSafTreeUri)
    assertTrue(vm.uiState.value.breadcrumbs.isEmpty())
    assertFalse(vm.uiState.value.isLoading)
  }

  @Test
  fun navigateUp_fromRoot_invalidatesPendingDirectoryLoad() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_nav_up"), "saf_grants.properties")
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3ARoot"
    val grantA = SafTreeGrant(treeA, "Root", 1_000L)
    val subFolder = BrowserEntry(
      id = "$treeA/document/Sub",
      displayName = "Sub",
      isDirectory = true,
      mimeType = "vnd.android.document/directory",
      sizeBytes = null,
      lastModifiedEpochMs = 1_000L,
      source = BrowserSource.SAF_TREE,
      pathOrUri = "$treeA/document/Sub",
      treeUriString = treeA,
      documentId = "subDoc",
    )

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String = "rootDoc"
        override fun resolveTreeLabel(treeUriString: String): String = "Root"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
          if (parentDocumentId == "rootDoc") listOf(subFolder) else listOf(safEntry(treeA, "sub-file.txt"))
      },
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
      ioDispatcher = io,
    )

    val rootJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantA) }
    io.runAll()
    assertTrue(rootJob.isCompleted)
    assertEquals(1, vm.uiState.value.breadcrumbs.size)

    val subJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.openEntry(subFolder) }
    assertTrue(vm.navigateUp())
    assertTrue(vm.uiState.value.breadcrumbs.isEmpty())
    assertNull(vm.uiState.value.activeSafTreeUri)

    io.runAll()
    assertTrue(subJob.isCompleted)

    assertTrue("Pending subfolder load must not repopulate after navigateUp", vm.uiState.value.entries.isEmpty())
    assertTrue(vm.uiState.value.breadcrumbs.isEmpty())
    assertNull(vm.uiState.value.activeSafTreeUri)
    assertFalse(vm.uiState.value.isLoading)
  }

  @Test
  fun concurrentAccessRefreshes_olderRefreshCannotOverwriteNewerAccessState() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_conc_refresh"), "saf_grants.properties")
    val grantStore = FileSafTreeGrantStore(grantsFile)
    val treeOld = "content://com.android.externalstorage.documents/tree/primary%3AOld"
    val treeNew = "content://com.android.externalstorage.documents/tree/primary%3ANew"
    val grantOld = SafTreeGrant(treeOld, "Old", 1_000L)
    val grantNew = SafTreeGrant(treeNew, "New", 2_000L)
    grantStore.saveGrant(grantOld)
    var refreshCall = 0

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String = "root"
        override fun resolveTreeLabel(treeUriString: String): String = "Label"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> = emptyList()
        override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> {
          refreshCall += 1
          return if (refreshCall == 1) listOf(grantNew) else listOf(grantOld)
        }
      },
      safTreeGrantStore = grantStore,
      ioDispatcher = io,
    )

    val refresh1 = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshAccessStatus() }
    val refresh2 = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshAccessStatus() }
    assertTrue(io.runLast()) // refresh2 completes FIRST (grantNew)
    assertTrue(refresh2.isCompleted)
    assertEquals(listOf(treeNew), vm.uiState.value.safGrants.map { it.treeUriString })

    io.runAll() // older refresh1 completes LAST (grantOld)
    assertTrue(refresh1.isCompleted)
    assertEquals(listOf(treeNew), vm.uiState.value.safGrants.map { it.treeUriString })
  }

  @Test
  fun coroutineCancellation_propagatesCancellationExceptionWithoutSettingErrorMessage() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_cancel"), "saf_grants.properties")
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3ACancel"
    val grantA = SafTreeGrant(treeA, "Cancel", 1_000L)
    val vol = StorageVolumeDescriptor("Primary", "/storage/primary", StorageVolumeKind.INTERNAL, true)

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String = "root"
        override fun resolveTreeLabel(treeUriString: String): String = "Cancel"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> = emptyList()
      },
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
      ioDispatcher = io,
    )

    // 1. openSafGrant cancellation.
    var safCancelled = false
    val safJob = launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        vm.openSafGrant(grantA)
      } catch (e: CancellationException) {
        safCancelled = true
        throw e
      }
    }
    safJob.cancel()
    testScheduler.runCurrent()
    io.runAll()
    assertTrue("openSafGrant must propagate CancellationException", safCancelled)
    assertNull("Cancelled openSafGrant must not set errorMessage", vm.uiState.value.errorMessage)

    // 2. onSafFolderPicked cancellation.
    var pickedCancelled = false
    val pickedJob = launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        vm.onSafFolderPicked(treeA)
      } catch (e: CancellationException) {
        pickedCancelled = true
        throw e
      }
    }
    pickedJob.cancel()
    testScheduler.runCurrent()
    io.runAll()
    assertTrue("onSafFolderPicked must propagate CancellationException", pickedCancelled)
    assertNull("Cancelled onSafFolderPicked must not set errorMessage", vm.uiState.value.errorMessage)

    // 3. loadDirectDirectory cancellation.
    val directVm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 33 }, externalStorageManagerCheck = { true }),
      storageVolumeProvider = StorageVolumeProvider { listOf(vol) },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String? = null
        override fun resolveTreeLabel(treeUriString: String): String = ""
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> = emptyList()
      },
      safTreeGrantStore = FileSafTreeGrantStore(File(tempFolder.newFolder("fb001_cancel_direct"), "saf.properties")),
      ioDispatcher = io,
    )
    var directCancelled = false
    val directJob = launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        directVm.openVolume(vol)
      } catch (e: CancellationException) {
        directCancelled = true
        throw e
      }
    }
    directJob.cancel()
    testScheduler.runCurrent()
    io.runAll()
    assertTrue("openVolume/loadDirectDirectory must propagate CancellationException", directCancelled)
    assertNull("Cancelled loadDirectDirectory must not set errorMessage", directVm.uiState.value.errorMessage)
  }

  @Test
  fun onSafFolderPicked_whenAccessRefreshOccursDuringLabelResolution_doesNotPublishStaleGrant() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_pick_race"), "saf_grants.properties")
    val grantStore = FileSafTreeGrantStore(grantsFile)
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3APicked"

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String = "root"
        override fun resolveTreeLabel(treeUriString: String): String = "Picked"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
          listOf(safEntry(treeA, "picked.txt"))
        override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> = emptyList()
      },
      safTreeGrantStore = grantStore,
      ioDispatcher = io,
    )

    val pickJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.onSafFolderPicked(treeA) }
    val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshAccessStatus() }
    assertTrue(io.runLast()) // refresh completes first
    assertTrue(refreshJob.isCompleted)

    io.runAll() // stale pick finishes
    assertTrue(pickJob.isCompleted)

    assertTrue("Stale pick must not publish entries", vm.uiState.value.entries.isEmpty())
    assertNull(vm.uiState.value.activeSafTreeUri)
    assertTrue(vm.uiState.value.safGrants.isEmpty())
    assertFalse(vm.uiState.value.isLoading)
  }

  @Test
  fun currentValidListing_publishesResultsNormally() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_valid"), "saf_grants.properties")
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3AValid"
    val grantA = SafTreeGrant(treeA, "Valid", 1_000L)

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String = "root"
        override fun resolveTreeLabel(treeUriString: String): String = "Valid"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
          listOf(safEntry(treeA, "ok.txt"))
      },
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
      ioDispatcher = io,
    )

    val job = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantA) }
    io.runAll()
    assertTrue(job.isCompleted)

    assertEquals(listOf("ok.txt"), vm.uiState.value.entries.map { it.displayName })
    assertEquals(treeA, vm.uiState.value.activeSafTreeUri)
    assertEquals(listOf("Valid"), vm.uiState.value.breadcrumbs.map { it.label })
    assertFalse(vm.uiState.value.isLoading)
    assertNull(vm.uiState.value.errorMessage)
  }

  @Test
  fun onSafFolderPicked_whenGrantRemovedWhileSaveQueued_doesNotRePersistRemovedGrant() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_p2_remove_race"), "saf_grants.properties")
    val grantStore = FileSafTreeGrantStore(grantsFile)
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3ARePicked"
    grantStore.saveGrant(SafTreeGrant(treeA, "RePicked", 1_000L))

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String = "root"
        override fun resolveTreeLabel(treeUriString: String): String = "RePicked"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
          listOf(safEntry(treeA, "should-stay-removed.txt"))
      },
      safTreeGrantStore = grantStore,
      ioDispatcher = io,
    )

    val pickJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.onSafFolderPicked(treeA) }
    assertTrue(io.runNext()) // resolveTreeLabel -> queues saveGrant

    val removeJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.removeSafGrant(treeA) }
    assertTrue(io.runLast()) // removeGrant
    assertTrue(io.runLast()) // readGrants
    assertTrue(removeJob.isCompleted)
    assertTrue(grantStore.readGrants().isEmpty())

    io.runAll() // queued saveGrant from stale pick runs now
    assertTrue(pickJob.isCompleted)

    assertTrue(
      "Authoritative removeSafGrant must prevent stale pick from re-persisting grant",
      grantStore.readGrants().isEmpty(),
    )
    assertTrue(vm.uiState.value.safGrants.isEmpty())
    assertNull(vm.uiState.value.activeSafTreeUri)
    assertTrue(vm.uiState.value.entries.isEmpty())
    assertFalse(vm.uiState.value.isLoading)
  }

  @Test
  fun refreshAccessStatus_whenRevokedDuringNewerFailedListing_clearsActiveFolder() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_p2_revoked_active"), "saf_grants.properties")
    val grantStore = FileSafTreeGrantStore(grantsFile)
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3ARevokedActive"
    val grantA = SafTreeGrant(treeA, "RevokedActive", 1_000L)
    grantStore.saveGrant(grantA)
    var grantActive = true
    var failListing = false

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String = "root"
        override fun resolveTreeLabel(treeUriString: String): String = "RevokedActive"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> {
          if (failListing) error("permission revoked")
          return listOf(safEntry(treeA, "old-secret.txt"))
        }
        override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> =
          if (grantActive) savedGrants else emptyList()
      },
      safTreeGrantStore = grantStore,
      ioDispatcher = io,
    )

    val initialJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantA) }
    io.runAll()
    assertTrue(initialJob.isCompleted)
    assertEquals(treeA, vm.uiState.value.activeSafTreeUri)
    assertEquals(listOf("old-secret.txt"), vm.uiState.value.entries.map { it.displayName })

    // Grant is revoked while refresh is queued; meanwhile a newer listing for the revoked tree fails.
    grantActive = false
    failListing = true
    val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshAccessStatus() }
    val newerListJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantA) }
    assertTrue(io.runLast()) // resolveRootDocumentId for newerListJob
    assertTrue(io.runLast()) // failing listChildDocuments for newerListJob
    assertTrue(newerListJob.isCompleted)
    assertEquals(treeA, vm.uiState.value.activeSafTreeUri)

    io.runAll() // refreshAccessStatus completes with empty reconciledGrants
    assertTrue(refreshJob.isCompleted)

    assertTrue(vm.uiState.value.safGrants.isEmpty())
    assertNull("Revoked active SAF URI must be cleared even if listingGeneration changed", vm.uiState.value.activeSafTreeUri)
    assertTrue("Revoked active breadcrumbs must be cleared", vm.uiState.value.breadcrumbs.isEmpty())
    assertTrue("Revoked active entries must be cleared", vm.uiState.value.entries.isEmpty())
    assertFalse("Stale loading state must be cleared for revoked active tree", vm.uiState.value.isLoading)
  }

  @Test
  fun openSafGrant_whenCancelled_clearsLoadingOnlyIfStillCurrentGeneration() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_p2_cancel_loading"), "saf_grants.properties")
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3ACancelA"
    val treeB = "content://com.android.externalstorage.documents/tree/primary%3ACancelB"
    val grantA = SafTreeGrant(treeA, "CancelA", 1_000L)
    val grantB = SafTreeGrant(treeB, "CancelB", 2_000L)

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String = "root"
        override fun resolveTreeLabel(treeUriString: String): String = "Cancel"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> = emptyList()
      },
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
      ioDispatcher = io,
    )

    // Case 1: Current request is cancelled -> isLoading must be cleared before rethrowing.
    var cancelledSingle = false
    val singleJob = launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        vm.openSafGrant(grantA)
      } catch (e: CancellationException) {
        cancelledSingle = true
        throw e
      }
    }
    assertTrue(vm.uiState.value.isLoading)
    singleJob.cancel()
    testScheduler.runCurrent()
    io.runAll()
    assertTrue(cancelledSingle)
    assertFalse("Cancelled current openSafGrant must clear isLoading", vm.uiState.value.isLoading)
    assertNull(vm.uiState.value.errorMessage)

    // Case 2: Older request A is cancelled after newer request B started -> B's loading state must remain true.
    var cancelledA = false
    val jobA = launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        vm.openSafGrant(grantA)
      } catch (e: CancellationException) {
        cancelledA = true
        throw e
      }
    }
    assertTrue(vm.uiState.value.isLoading)
    val jobB = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantB) }
    try {
      assertTrue(vm.uiState.value.isLoading)

      jobA.cancel()
      testScheduler.runCurrent()
      assertTrue(io.runNext()) // resume cancelled jobA while jobB stays queued
      assertTrue(cancelledA)
      assertTrue("Cancelling stale request A must not clear newer request B's loading state", vm.uiState.value.isLoading)
    } finally {
      io.runAll()
    }
    assertTrue(jobB.isCompleted)
    assertFalse(vm.uiState.value.isLoading)
  }

  @Test
  fun onSafFolderPicked_whenAccessRefreshRunsDuringLabelResolutionAndPermissionHeld_persistsAndOpensNewGrant() =
    runTest(timeout = 10.seconds) {
      val io = ManualQueueDispatcher(testScheduler::runCurrent)
      val grantsFile = File(tempFolder.newFolder("fb001_p2_pick_preserve"), "saf_grants.properties")
      val grantStore = FileSafTreeGrantStore(grantsFile)
      val treeA = "content://com.android.externalstorage.documents/tree/primary%3ANewlyPicked"

      val vm = BrowserUiViewModel(
        allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
        storageVolumeProvider = StorageVolumeProvider { emptyList() },
        directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
        safTreeBrowser = object : SafTreeBrowser {
          override fun resolveRootDocumentId(treeUriString: String): String = "root"
          override fun resolveTreeLabel(treeUriString: String): String = "NewlyPicked"
          override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
            listOf(safEntry(treeA, "picked.txt"))
          override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> = savedGrants
        },
        safTreeGrantStore = grantStore,
        ioDispatcher = io,
      )

      val pickJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.onSafFolderPicked(treeA) }
      val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshAccessStatus() }
      assertTrue(io.runLast()) // ON_RESUME refresh reads empty store before pick saves
      assertTrue(refreshJob.isCompleted)
      assertTrue(vm.uiState.value.safGrants.isEmpty())

      io.runAll() // pick finishes label resolution and reconciles
      assertTrue(pickJob.isCompleted)

      assertEquals(
        "Newly picked folder with valid system permission must be persisted despite concurrent refresh",
        listOf(treeA),
        grantStore.readGrants().map { it.treeUriString },
      )
      assertEquals(listOf(treeA), vm.uiState.value.safGrants.map { it.treeUriString })
      assertEquals(treeA, vm.uiState.value.activeSafTreeUri)
      assertEquals(listOf("picked.txt"), vm.uiState.value.entries.map { it.displayName })
      assertFalse(vm.uiState.value.isLoading)
      assertNull(vm.uiState.value.errorMessage)
    }


  @Test
  fun refreshAccessStatus_doesNotDeleteGrantWhenPickerStartsAfterRevocationSnapshot() =
    runTest(timeout = 10.seconds) {
      val io = ManualQueueDispatcher(testScheduler::runCurrent)
      val grantsFile = File(tempFolder.newFolder("fb001_refresh_picker_fence"), "saf_grants.properties")
      val grantStore = FileSafTreeGrantStore(grantsFile)
      val treeA = "content://com.android.externalstorage.documents/tree/primary%3ARePickedDuringRefresh"
      grantStore.saveGrant(SafTreeGrant(treeA, "RePicked", 1_000L))
      lateinit var vm: BrowserUiViewModel
      var pickerTriggered = false
      lateinit var pickJob: kotlinx.coroutines.Job

      vm = BrowserUiViewModel(
        allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
        storageVolumeProvider = StorageVolumeProvider { emptyList() },
        directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
        safTreeBrowser = object : SafTreeBrowser {
          override fun resolveRootDocumentId(treeUriString: String): String = "root"
          override fun resolveTreeLabel(treeUriString: String): String = "RePicked"
          override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
            listOf(safEntry(treeA, "re-picked.txt"))
          override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> {
            if (!pickerTriggered) {
              pickerTriggered = true
              // Simulate picker return after refresh captured its old permission snapshot,
              // but before refresh applies its stale removal decision.
              pickJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.onSafFolderPicked(treeA) }
              return emptyList()
            }
            return savedGrants
          }
        },
        safTreeGrantStore = grantStore,
        ioDispatcher = io,
      )

      val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshAccessStatus() }
      assertTrue(io.runNext()) // refresh snapshot + stale permission reconciliation; starts picker
      assertTrue(refreshJob.isCompleted)
      io.runAll() // picker label resolution, revalidation, persistence and listing
      assertTrue(pickJob.isCompleted)

      assertEquals(listOf(treeA), grantStore.readGrants().map { it.treeUriString })
      assertEquals(listOf(treeA), vm.uiState.value.safGrants.map { it.treeUriString })
      assertEquals(treeA, vm.uiState.value.activeSafTreeUri)
      assertEquals(listOf("re-picked.txt"), vm.uiState.value.entries.map { it.displayName })
      assertFalse(vm.uiState.value.isLoading)
      assertNull(vm.uiState.value.errorMessage)
    }


  @Test
  fun onSafFolderPicked_whenRefreshStartsAfterAccessCheck_butBeforeSave_reAdoptsCurrentGeneration() =
    runTest(timeout = 10.seconds) {
      val io = ManualQueueDispatcher(testScheduler::runCurrent)
      val grantsFile = File(tempFolder.newFolder("fb001_p2_refresh_after_check"), "saf_grants.properties")
      val grantStore = FileSafTreeGrantStore(grantsFile)
      val treeA = "content://com.android.externalstorage.documents/tree/primary%3ARefreshAfterCheck"

      val vm = BrowserUiViewModel(
        allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
        storageVolumeProvider = StorageVolumeProvider { emptyList() },
        directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
        safTreeBrowser = object : SafTreeBrowser {
          override fun resolveRootDocumentId(treeUriString: String): String = "root"
          override fun resolveTreeLabel(treeUriString: String): String = "RefreshAfterCheck"
          override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
            listOf(safEntry(treeUriString, "picked-after-refresh.txt"))
          override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> =
            savedGrants
        },
        safTreeGrantStore = grantStore,
        ioDispatcher = io,
      )

      val pickJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.onSafFolderPicked(treeA) }
      assertTrue(io.runNext()) // label resolution; picker samples accessChanged=false and queues save

      val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshAccessStatus() }
      assertTrue(io.runLast()) // refresh snapshots the store before the queued saveGrant
      assertTrue(refreshJob.isCompleted)
      assertTrue(grantStore.readGrants().isEmpty())

      io.runAll() // saveGrant completes; picker must detect the newer access generation and re-adopt
      assertTrue(pickJob.isCompleted)
      assertEquals(listOf(treeA), grantStore.readGrants().map { it.treeUriString })
      assertEquals(listOf(treeA), vm.uiState.value.safGrants.map { it.treeUriString })
      assertEquals(treeA, vm.uiState.value.activeSafTreeUri)
      assertEquals(listOf("picked-after-refresh.txt"), vm.uiState.value.entries.map { it.displayName })
      assertFalse(vm.uiState.value.isLoading)
      assertNull(vm.uiState.value.errorMessage)
    }

  @Test
  fun refreshAccessStatus_revokedTreeADoesNotClearNewerTreeBLoadingState() = runTest(timeout = 10.seconds) {
    val io = ManualQueueDispatcher(testScheduler::runCurrent)
    val grantsFile = File(tempFolder.newFolder("fb001_p2_preserve_new_loading"), "saf_grants.properties")
    val grantStore = FileSafTreeGrantStore(grantsFile)
    val treeA = "content://com.android.externalstorage.documents/tree/primary%3AOldA"
    val treeB = "content://com.android.externalstorage.documents/tree/primary%3ANewerB"
    val grantA = SafTreeGrant(treeA, "OldA", 1_000L)
    val grantB = SafTreeGrant(treeB, "NewerB", 2_000L)
    grantStore.saveGrant(grantA)
    grantStore.saveGrant(grantB)

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = object : SafTreeBrowser {
        override fun resolveRootDocumentId(treeUriString: String): String = "root"
        override fun resolveTreeLabel(treeUriString: String): String =
          if (treeUriString == treeA) "OldA" else "NewerB"
        override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
          listOf(safEntry(treeUriString, "newer-b.txt"))
        override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> =
          savedGrants.filter { it.treeUriString == treeB }
      },
      safTreeGrantStore = grantStore,
      ioDispatcher = io,
    )

    val initialJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantA) }
    io.runAll()
    assertTrue(initialJob.isCompleted)
    assertEquals(treeA, vm.uiState.value.activeSafTreeUri)

    // Refresh invalidates old requests; B starts after that invalidation but before refresh
    // reconciliation publishes. A is still the displayed folder while B is loading.
    val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshAccessStatus() }
    val newerListingJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.openSafGrant(grantB) }
    assertTrue(vm.uiState.value.isLoading)

    assertTrue(io.runNext()) // refresh reconciliation completes first
    assertTrue(refreshJob.isCompleted)
    assertTrue("Revoked A's stale folder data must be cleared", vm.uiState.value.entries.isEmpty())
    assertNull(vm.uiState.value.activeSafTreeUri)
    assertTrue("Newer B listing must remain loading after refresh clears A", vm.uiState.value.isLoading)

    io.runAll()
    assertTrue(newerListingJob.isCompleted)
    assertEquals(treeB, vm.uiState.value.activeSafTreeUri)
    assertEquals(listOf("newer-b.txt"), vm.uiState.value.entries.map { it.displayName })
    assertFalse(vm.uiState.value.isLoading)
    assertNull(vm.uiState.value.errorMessage)
  }


  @Test
  fun onSafFolderPicked_refreshDuringRootLookup_stillOpensCommittedSelection() =
    runTest(timeout = 10.seconds) {
      val io = ManualQueueDispatcher(testScheduler::runCurrent)
      val grantsFile = File(tempFolder.newFolder("fb001_p2_refresh_during_root"), "saf_grants.properties")
      val grantStore = FileSafTreeGrantStore(grantsFile)
      val treeA = "content://com.android.externalstorage.documents/tree/primary%3ARefreshDuringRoot"

      val vm = BrowserUiViewModel(
        allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
        storageVolumeProvider = StorageVolumeProvider { emptyList() },
        directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
        safTreeBrowser = object : SafTreeBrowser {
          override fun resolveRootDocumentId(treeUriString: String): String = "root"
          override fun resolveTreeLabel(treeUriString: String): String = "RefreshDuringRoot"
          override fun listChildDocuments(treeUriString: String, parentDocumentId: String): List<BrowserEntry> =
            listOf(safEntry(treeA, "committed-picked.txt"))
          override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> =
            savedGrants
        },
        safTreeGrantStore = grantStore,
        ioDispatcher = io,
      )

      val pickJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.onSafFolderPicked(treeA) }
      assertTrue(io.runNext()) // resolve label
      assertTrue(io.runNext()) // persist grant
      assertTrue(io.runNext()) // read grants; root-document lookup is now queued

      val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) { vm.refreshAccessStatus() }
      assertTrue(io.runLast()) // refresh completes after the committed grant is visible
      assertTrue(refreshJob.isCompleted)
      assertEquals(listOf(treeA), vm.uiState.value.safGrants.map { it.treeUriString })

      io.runAll() // root lookup and child listing must re-adopt the committed picker request
      assertTrue(pickJob.isCompleted)
      assertEquals(treeA, vm.uiState.value.activeSafTreeUri)
      assertEquals(listOf("RefreshDuringRoot"), vm.uiState.value.breadcrumbs.map { it.label })
      assertEquals(listOf("committed-picked.txt"), vm.uiState.value.entries.map { it.displayName })
      assertFalse(vm.uiState.value.isLoading)
      assertNull(vm.uiState.value.errorMessage)
    }



  @Test
  fun committedPickerListing_doesNotPublishAfterRefreshRevokesItsGrant() =
    runTest(timeout = 10.seconds) {
      val rootLookupEntered = CountDownLatch(1)
      val allowRootLookupReturn = CountDownLatch(1)
      val refreshReconcileEntered = CountDownLatch(1)
      val allowRefreshReconcileReturn = CountDownLatch(1)
      val childListingEntered = CountDownLatch(1)
      val allowChildListingReturn = CountDownLatch(1)
      val reconcileCalls = AtomicInteger(0)
      val grantsFile = File(tempFolder.newFolder("fb001_committed_pick_revoked"), "saf_grants.properties")
      val grantStore = FileSafTreeGrantStore(grantsFile)
      val treeA = "content://com.android.externalstorage.documents/tree/primary%3ACommittedRevoked"

      val vm = BrowserUiViewModel(
        allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
        storageVolumeProvider = StorageVolumeProvider { emptyList() },
        directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
        safTreeBrowser = object : SafTreeBrowser {
          override fun resolveTreeLabel(treeUriString: String): String = "CommittedRevoked"

          override fun resolveRootDocumentId(treeUriString: String): String {
            rootLookupEntered.countDown()
            check(allowRootLookupReturn.await(5, TimeUnit.SECONDS))
            return "root"
          }

          override fun listChildDocuments(
            treeUriString: String,
            parentDocumentId: String,
          ): List<BrowserEntry> {
            childListingEntered.countDown()
            check(allowChildListingReturn.await(5, TimeUnit.SECONDS))
            return listOf(safEntry(treeA, "must-not-publish.txt"))
          }

          override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> {
            return if (reconcileCalls.incrementAndGet() == 1) {
              // Hold refresh after its snapshot while the picker re-adopts its committed request.
              refreshReconcileEntered.countDown()
              check(allowRefreshReconcileReturn.await(5, TimeUnit.SECONDS))
              emptyList()
            } else {
              savedGrants
            }
          }
        },
        safTreeGrantStore = grantStore,
        ioDispatcher = Dispatchers.IO,
      )

      val pickJob = launch(start = CoroutineStart.UNDISPATCHED) {
        vm.onSafFolderPicked(treeA)
      }
      assertTrue(withContext(Dispatchers.IO) { rootLookupEntered.await(5, TimeUnit.SECONDS) })

      val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) {
        vm.refreshAccessStatus()
      }
      assertTrue(withContext(Dispatchers.IO) { refreshReconcileEntered.await(5, TimeUnit.SECONDS) })

      // Refresh invalidated the original request. Root completion makes the committed picker
      // revalidate and re-adopt while refresh is still holding its stale grant snapshot.
      allowRootLookupReturn.countDown()
      assertTrue(withContext(Dispatchers.IO) { childListingEntered.await(5, TimeUnit.SECONDS) })

      // Revoke the persisted grant after re-adoption but before the child listing completes.
      allowRefreshReconcileReturn.countDown()
      refreshJob.join()
      assertTrue(grantStore.readGrants().isEmpty())

      allowChildListingReturn.countDown()
      pickJob.join()

      assertTrue("Revoked committed picker must not publish child entries", vm.uiState.value.entries.isEmpty())
      assertNull("Revoked committed picker must not become active", vm.uiState.value.activeSafTreeUri)
      assertTrue("Revoked committed picker must not publish breadcrumbs", vm.uiState.value.breadcrumbs.isEmpty())
      assertFalse("Revoked committed picker must clear its loading state", vm.uiState.value.isLoading)
    }

}
