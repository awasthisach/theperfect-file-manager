package com.theperfect.feature.browser

import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.browser.BrowserAccessMode
import com.theperfect.core.model.browser.BrowserEntry
import com.theperfect.core.model.browser.BrowserSortDirection
import com.theperfect.core.model.browser.BrowserSortField
import com.theperfect.core.model.browser.BrowserSortSpec
import com.theperfect.core.model.browser.BrowserSource
import com.theperfect.core.model.browser.DirectDirectoryBrowser
import com.theperfect.core.model.browser.SafTreeBrowser
import com.theperfect.core.model.browser.SafTreeGrant
import com.theperfect.core.model.search.AllFilesAccessStatus
import com.theperfect.core.model.search.StorageVolumeDescriptor
import com.theperfect.core.model.search.StorageVolumeKind
import com.theperfect.core.model.search.StorageVolumeProvider
import com.theperfect.core.storage.browser.FileSafTreeGrantStore
import com.theperfect.core.storage.browser.LocalDirectDirectoryBrowser
import com.theperfect.core.storage.permission.AndroidAllFilesAccessGate
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserUiViewModelTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class FakeSafTreeBrowser(
    private val treeChildren: Map<Pair<String, String>, List<BrowserEntry>>,
    private val rootDocIds: Map<String, String>,
    private val labels: Map<String, String> = emptyMap(),
  ) : SafTreeBrowser {
    override fun resolveRootDocumentId(treeUriString: String): String? = rootDocIds[treeUriString]

    override fun resolveTreeLabel(treeUriString: String): String =
      labels[treeUriString] ?: "SAF Folder"

    override fun listChildDocuments(
      treeUriString: String,
      parentDocumentId: String,
    ): List<BrowserEntry> = treeChildren[treeUriString to parentDocumentId].orEmpty()
  }

  @Test
  fun api26To29_selectsSafFallbackPath_andBrowsesPickedSafTreeWithoutDirectVolumes() = runTest {
    val dispatcher = UnconfinedTestDispatcher(testScheduler)
    val grantsFile = File(tempFolder.newFolder("saf_api29"), "saf_grants.properties")
    val volumeCalls = AtomicInteger(0)

    val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments"
    val rootDocId = "primary:Documents"
    val subDocId = "primary:Documents/Receipts"

    val subFolderEntry = BrowserEntry(
      id = "$treeUri/document/Receipts",
      displayName = "Receipts",
      isDirectory = true,
      mimeType = "vnd.android.document/directory",
      sizeBytes = null,
      lastModifiedEpochMs = 2_000L,
      source = BrowserSource.SAF_TREE,
      pathOrUri = "$treeUri/document/Receipts",
      treeUriString = treeUri,
      documentId = subDocId,
    )
    val rootFileEntry = BrowserEntry(
      id = "$treeUri/document/budget.pdf",
      displayName = "budget.pdf",
      isDirectory = false,
      mimeType = "application/pdf",
      sizeBytes = 4_096L,
      lastModifiedEpochMs = 3_000L,
      source = BrowserSource.SAF_TREE,
      pathOrUri = "$treeUri/document/budget.pdf",
      treeUriString = treeUri,
      documentId = "primary:Documents/budget.pdf",
    )
    val nestedFileEntry = BrowserEntry(
      id = "$treeUri/document/jan.pdf",
      displayName = "jan.pdf",
      isDirectory = false,
      mimeType = "application/pdf",
      sizeBytes = 1_024L,
      lastModifiedEpochMs = 4_000L,
      source = BrowserSource.SAF_TREE,
      pathOrUri = "$treeUri/document/jan.pdf",
      treeUriString = treeUri,
      documentId = "primary:Documents/Receipts/jan.pdf",
    )

    val gateApi29 = AndroidAllFilesAccessGate(
      sdkIntProvider = { 29 },
      externalStorageManagerCheck = { true },
    )
    val vm = BrowserUiViewModel(
      allFilesAccessGate = gateApi29,
      storageVolumeProvider = StorageVolumeProvider {
        volumeCalls.incrementAndGet()
        emptyList()
      },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = FakeSafTreeBrowser(
        treeChildren = mapOf(
          (treeUri to rootDocId) to listOf(rootFileEntry, subFolderEntry),
          (treeUri to subDocId) to listOf(nestedFileEntry),
        ),
        rootDocIds = mapOf(treeUri to rootDocId),
        labels = mapOf(treeUri to "Documents"),
      ),
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
      clockEpochMs = { 5_000L },
      ioDispatcher = dispatcher,
    )

    vm.refreshAccessStatus()

    assertEquals(AllFilesAccessStatus.NOT_SUPPORTED, vm.uiState.value.allFilesAccessStatus)
    assertEquals(BrowserAccessMode.SAF_FALLBACK, vm.uiState.value.accessMode)
    assertEquals("API 26-29 SAF fallback must NOT query direct storage volumes", 0, volumeCalls.get())
    assertTrue(vm.uiState.value.volumes.isEmpty())

    // Pick SAF folder via picker callback -> persists grant and opens root children (folders-first).
    vm.onSafFolderPicked(treeUri)
    assertEquals(1, vm.uiState.value.safGrants.size)
    assertEquals("Documents", vm.uiState.value.safGrants[0].displayLabel)
    assertEquals(listOf("Receipts", "budget.pdf"), vm.uiState.value.entries.map { it.displayName })
    assertEquals(1, vm.uiState.value.breadcrumbs.size)

    // Navigate into subfolder inside SAF tree.
    vm.openEntry(subFolderEntry)
    assertEquals(2, vm.uiState.value.breadcrumbs.size)
    assertEquals(listOf("jan.pdf"), vm.uiState.value.entries.map { it.displayName })

    // Navigate up returns to root folder, second navigateUp returns to SAF hub.
    assertTrue(vm.navigateUp())
    assertEquals(1, vm.uiState.value.breadcrumbs.size)
    assertTrue(vm.navigateUp())
    assertTrue(vm.uiState.value.breadcrumbs.isEmpty())
    assertNull(vm.uiState.value.activeSafTreeUri)

    // Removing SAF grant clears store and state.
    vm.removeSafGrant(treeUri)
    assertTrue(vm.uiState.value.safGrants.isEmpty())
  }

  @Test
  fun api30PlusGranted_selectsManageAllFilesPath_andExcludesVaultDirectories() = runTest {
    val dispatcher = UnconfinedTestDispatcher(testScheduler)
    val grantsFile = File(tempFolder.newFolder("saf_api30"), "saf_grants.properties")
    val volumeRoot = tempFolder.newFolder("fake_primary_root")
    val workDir = File(volumeRoot, "Work").apply { mkdirs() }
    File(workDir, "report.pdf").writeText("quarterly report")
    val vaultDir = File(volumeRoot, "vault").apply { mkdirs() }
    File(vaultDir, "hidden.tpvb").writeText("encrypted")
    File(volumeRoot, "zeta.txt").writeText("1234567890")
    File(volumeRoot, "alpha.txt").writeText("12")

    val gateApi30Granted = AndroidAllFilesAccessGate(
      sdkIntProvider = { 30 },
      externalStorageManagerCheck = { true },
    )
    val volume = StorageVolumeDescriptor(
      id = "primary",
      rootCanonicalPath = volumeRoot.canonicalPath,
      kind = StorageVolumeKind.INTERNAL,
      isMounted = true,
    )

    val vm = BrowserUiViewModel(
      allFilesAccessGate = gateApi30Granted,
      storageVolumeProvider = StorageVolumeProvider { listOf(volume) },
      directDirectoryBrowser = LocalDirectDirectoryBrowser(),
      safTreeBrowser = FakeSafTreeBrowser(emptyMap(), emptyMap()),
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
      excludedVaultRootPathsProvider = { setOf(vaultDir.canonicalPath) },
      ioDispatcher = dispatcher,
    )

    vm.refreshAccessStatus()

    assertEquals(AllFilesAccessStatus.GRANTED, vm.uiState.value.allFilesAccessStatus)
    assertEquals(BrowserAccessMode.MANAGE_ALL_FILES, vm.uiState.value.accessMode)
    assertEquals(listOf(volume), vm.uiState.value.volumes)
    assertTrue(vm.uiState.value.safGrants.isEmpty())

    // Open volume root -> folders first, vault directory strictly excluded.
    vm.openVolume(volume)
    val names = vm.uiState.value.entries.map { it.displayName }
    assertEquals(listOf("Work", "alpha.txt", "zeta.txt"), names)
    assertFalse("Vault directory must not appear in MANAGE path browsing", "vault" in names)

    // Sort by SIZE descending keeps folders first, then largest file first.
    vm.setSortSpec(BrowserSortSpec(field = BrowserSortField.SIZE, direction = BrowserSortDirection.DESCENDING))
    assertEquals(
      listOf("Work", "zeta.txt", "alpha.txt"),
      vm.uiState.value.entries.map { it.displayName },
    )

    // Enter subfolder and navigate back up.
    val workEntry = vm.uiState.value.entries.first { it.displayName == "Work" }
    vm.openEntry(workEntry)
    assertEquals(listOf("report.pdf"), vm.uiState.value.entries.map { it.displayName })
    assertTrue(vm.navigateUp())
    assertEquals(1, vm.uiState.value.breadcrumbs.size)
  }

  @Test
  fun api30PlusRequired_blocksDirectVolumesUntilPermissionIsGranted() = runTest {
    val dispatcher = UnconfinedTestDispatcher(testScheduler)
    val grantsFile = File(tempFolder.newFolder("saf_api30_req"), "saf_grants.properties")
    var granted = false
    val gate = AndroidAllFilesAccessGate(
      sdkIntProvider = { 33 },
      externalStorageManagerCheck = { granted },
    )
    val volume = StorageVolumeDescriptor(
      id = "primary",
      rootCanonicalPath = "/storage/emulated/0",
      kind = StorageVolumeKind.INTERNAL,
      isMounted = true,
    )

    val vm = BrowserUiViewModel(
      allFilesAccessGate = gate,
      storageVolumeProvider = StorageVolumeProvider { if (granted) listOf(volume) else emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = FakeSafTreeBrowser(emptyMap(), emptyMap()),
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
      ioDispatcher = dispatcher,
    )

    vm.refreshAccessStatus()
    assertEquals(BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED, vm.uiState.value.accessMode)
    assertTrue(vm.uiState.value.volumes.isEmpty())

    // Simulate user granting MANAGE_EXTERNAL_STORAGE in system settings and returning.
    granted = true
    vm.refreshAccessStatus()
    assertEquals(BrowserAccessMode.MANAGE_ALL_FILES, vm.uiState.value.accessMode)
    assertEquals(listOf(volume), vm.uiState.value.volumes)
  }

  @Test
  fun vaultItems_areVisibleOnlyWhenUnlocked_andClearedImmediatelyOnLock() {
    val grantsFile = File(tempFolder.newFolder("saf_vault_vis"), "saf_grants.properties")
    val sampleVaultItem = VaultItemRecord(
      id = "vault-item-1",
      folderId = "root",
      displayName = "Passport Scan",
      mimeType = "text/plain",
      sizeBytes = 128L,
      contentSha256 = "abc123",
      storageRelativePath = "vault-item-1.tpvb",
      createdAtEpochMs = 1_000L,
      updatedAtEpochMs = 1_000L,
    )

    val vm = BrowserUiViewModel(
      allFilesAccessGate = AndroidAllFilesAccessGate(sdkIntProvider = { 29 }),
      storageVolumeProvider = StorageVolumeProvider { emptyList() },
      directDirectoryBrowser = DirectDirectoryBrowser { _, _ -> emptyList() },
      safTreeBrowser = FakeSafTreeBrowser(emptyMap(), emptyMap()),
      safTreeGrantStore = FileSafTreeGrantStore(grantsFile),
    )

    // Locked by default -> zero vault items even if caller erroneously passes non-empty list.
    vm.updateVaultVisibility(isUnlocked = false, items = listOf(sampleVaultItem))
    assertFalse(vm.uiState.value.isVaultUnlocked)
    assertTrue(vm.uiState.value.unlockedVaultItems.isEmpty())

    // Unlocked -> vault items appear.
    vm.updateVaultVisibility(isUnlocked = true, items = listOf(sampleVaultItem))
    assertTrue(vm.uiState.value.isVaultUnlocked)
    assertEquals(listOf(sampleVaultItem), vm.uiState.value.unlockedVaultItems)

    // Re-locked -> vault items clear immediately.
    vm.updateVaultVisibility(isUnlocked = false, items = listOf(sampleVaultItem))
    assertFalse(vm.uiState.value.isVaultUnlocked)
    assertTrue(vm.uiState.value.unlockedVaultItems.isEmpty())
  }
}
