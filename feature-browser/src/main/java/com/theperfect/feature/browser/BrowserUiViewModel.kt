package com.theperfect.feature.browser

import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.browser.BrowserAccessMode
import com.theperfect.core.model.browser.BrowserBreadcrumb
import com.theperfect.core.model.browser.BrowserEntry
import com.theperfect.core.model.browser.BrowserSortDirection
import com.theperfect.core.model.browser.BrowserSortField
import com.theperfect.core.model.browser.BrowserSortSpec
import com.theperfect.core.model.browser.BrowserSource
import com.theperfect.core.model.browser.DirectDirectoryBrowser
import com.theperfect.core.model.browser.SafTreeBrowser
import com.theperfect.core.model.browser.SafTreeGrant
import com.theperfect.core.model.browser.SafTreeGrantStore
import com.theperfect.core.model.search.AllFilesAccessGate
import com.theperfect.core.model.search.AllFilesAccessStatus
import com.theperfect.core.model.search.StorageVolumeDescriptor
import com.theperfect.core.model.search.StorageVolumeProvider
import com.theperfect.core.storage.browser.SafUriValidator
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Pure Kotlin ViewModel/controller for Item B3 File Browser (manual constructor injection, zero Hilt).
 *
 * Routes storage browsing strictly via [allFilesAccessGate]:
 * - API 30+ `GRANTED` -> [BrowserAccessMode.MANAGE_ALL_FILES] (`storageVolumeProvider` + `directDirectoryBrowser`)
 * - API 30+ `REQUIRED` -> [BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED] (permission explanation & settings CTA)
 * - API 26-29 `NOT_SUPPORTED` -> [BrowserAccessMode.SAF_FALLBACK] (SAF folder picker + `DocumentsContract` tree browser)
 *
 * Vault items are exposed ONLY when [updateVaultVisibility] is called with `isUnlocked = true`,
 * and are cleared immediately whenever the Vault locks.
 */
class BrowserUiViewModel(
  private val allFilesAccessGate: AllFilesAccessGate,
  private val storageVolumeProvider: StorageVolumeProvider,
  private val directDirectoryBrowser: DirectDirectoryBrowser,
  private val safTreeBrowser: SafTreeBrowser,
  private val safTreeGrantStore: SafTreeGrantStore,
  private val excludedVaultRootPathsProvider: () -> Set<String> = { emptySet() },
  private val clockEpochMs: () -> Long = System::currentTimeMillis,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  private val initialStatus = allFilesAccessGate.currentStatus()
  private val _uiState = MutableStateFlow(
    BrowserUiState(
      allFilesAccessStatus = initialStatus,
      accessMode = resolveAccessMode(initialStatus),
    )
  )
  val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

  suspend fun refreshAccessStatus() {
    val status = allFilesAccessGate.currentStatus()
    val mode = resolveAccessMode(status)
    when (mode) {
      BrowserAccessMode.MANAGE_ALL_FILES -> {
        val volumes = withContext(ioDispatcher) {
          storageVolumeProvider.getVolumes().filter { it.isMounted }
        }
        val preserveDir = _uiState.value.accessMode == BrowserAccessMode.MANAGE_ALL_FILES &&
          _uiState.value.breadcrumbs.isNotEmpty()
        _uiState.update { current ->
          current.copy(
            allFilesAccessStatus = status,
            accessMode = mode,
            volumes = volumes,
            safGrants = emptyList(),
            activeSafTreeUri = null,
            breadcrumbs = if (preserveDir) current.breadcrumbs else emptyList(),
            entries = if (preserveDir) current.entries else emptyList(),
            isLoading = false,
            errorMessage = null,
          )
        }
      }

      BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED -> {
        _uiState.update { current ->
          current.copy(
            allFilesAccessStatus = status,
            accessMode = mode,
            volumes = emptyList(),
            safGrants = emptyList(),
            activeSafTreeUri = null,
            breadcrumbs = emptyList(),
            entries = emptyList(),
            isLoading = false,
            errorMessage = null,
          )
        }
      }

      BrowserAccessMode.SAF_FALLBACK -> {
        val reconciledGrants = withContext(ioDispatcher) {
          val saved = safTreeGrantStore.readGrants()
          val active = safTreeBrowser.reconcilePersistedGrantUris(saved)
          val activeUris = active.map { it.treeUriString }.toSet()
          saved.filterNot { it.treeUriString in activeUris }.forEach { revoked ->
            safTreeGrantStore.removeGrant(revoked.treeUriString)
          }
          active
        }
        val currentTree = _uiState.value.activeSafTreeUri
        val treeStillActive = currentTree != null &&
          reconciledGrants.any { it.treeUriString == currentTree }
        _uiState.update { current ->
          current.copy(
            allFilesAccessStatus = status,
            accessMode = mode,
            volumes = emptyList(),
            safGrants = reconciledGrants,
            activeSafTreeUri = if (treeStillActive) currentTree else null,
            breadcrumbs = if (treeStillActive) current.breadcrumbs else emptyList(),
            entries = if (treeStillActive) current.entries else emptyList(),
            isLoading = false,
            errorMessage = null,
          )
        }
      }
    }
  }

  suspend fun openVolume(volume: StorageVolumeDescriptor) {
    if (_uiState.value.accessMode != BrowserAccessMode.MANAGE_ALL_FILES) return
    val label = volume.id.ifBlank { volume.rootCanonicalPath }
    val rootBreadcrumb = BrowserBreadcrumb(id = volume.rootCanonicalPath, label = label)
    loadDirectDirectory(
      directoryPath = volume.rootCanonicalPath,
      nextBreadcrumbs = listOf(rootBreadcrumb),
    )
  }

  suspend fun onSafFolderPicked(
    treeUriString: String,
    displayLabelOverride: String? = null,
  ) {
    if (_uiState.value.accessMode != BrowserAccessMode.SAF_FALLBACK) return
    if (!SafUriValidator.isValidContentUri(treeUriString)) {
      _uiState.update { it.copy(errorMessage = "Selected folder URI is not a valid SAF content URI.") }
      return
    }
    _uiState.update { it.copy(isLoading = true, errorMessage = null) }
    try {
      val label = withContext(ioDispatcher) {
        displayLabelOverride?.trim()?.takeIf { it.isNotEmpty() }
          ?: safTreeBrowser.resolveTreeLabel(treeUriString)
      }
      val grant = SafTreeGrant(
        treeUriString = treeUriString,
        displayLabel = label,
        grantedAtEpochMs = clockEpochMs(),
      )
      withContext(ioDispatcher) {
        safTreeGrantStore.saveGrant(grant)
      }
      val updatedGrants = withContext(ioDispatcher) { safTreeGrantStore.readGrants() }
      _uiState.update { it.copy(safGrants = updatedGrants, errorMessage = null) }
      openSafGrant(grant)
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          isLoading = false,
          errorMessage = e.message ?: "Unable to open selected folder.",
        )
      }
    }
  }

  suspend fun openSafGrant(grant: SafTreeGrant) {
    if (_uiState.value.accessMode != BrowserAccessMode.SAF_FALLBACK) return
    _uiState.update { it.copy(isLoading = true, errorMessage = null) }
    try {
      val rootDocId = withContext(ioDispatcher) {
        safTreeBrowser.resolveRootDocumentId(grant.treeUriString)
      }
      if (rootDocId.isNullOrBlank()) {
        _uiState.update {
          it.copy(
            isLoading = false,
            errorMessage = "Unable to resolve SAF root folder.",
          )
        }
        return
      }
      val rootCrumb = BrowserBreadcrumb(id = rootDocId, label = grant.displayLabel)
      loadSafDirectory(
        treeUriString = grant.treeUriString,
        documentId = rootDocId,
        nextBreadcrumbs = listOf(rootCrumb),
      )
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          isLoading = false,
          errorMessage = e.message ?: "Unable to open SAF folder.",
        )
      }
    }
  }

  suspend fun removeSafGrant(treeUriString: String) {
    withContext(ioDispatcher) {
      safTreeGrantStore.removeGrant(treeUriString)
    }
    val remaining = withContext(ioDispatcher) { safTreeGrantStore.readGrants() }
    val wasActive = _uiState.value.activeSafTreeUri == treeUriString
    _uiState.update { current ->
      current.copy(
        safGrants = remaining,
        activeSafTreeUri = if (wasActive) null else current.activeSafTreeUri,
        breadcrumbs = if (wasActive) emptyList() else current.breadcrumbs,
        entries = if (wasActive) emptyList() else current.entries,
        errorMessage = null,
      )
    }
  }

  suspend fun openEntry(entry: BrowserEntry) {
    if (!entry.isDirectory) return
    val current = _uiState.value
    when (entry.source) {
      BrowserSource.DIRECT_VOLUME -> {
        if (current.accessMode != BrowserAccessMode.MANAGE_ALL_FILES) return
        if (current.breadcrumbs.lastOrNull()?.id == entry.pathOrUri) return
        val nextCrumbs = current.breadcrumbs + BrowserBreadcrumb(
          id = entry.pathOrUri,
          label = entry.displayName,
        )
        loadDirectDirectory(
          directoryPath = entry.pathOrUri,
          nextBreadcrumbs = nextCrumbs,
        )
      }

      BrowserSource.SAF_TREE -> {
        if (current.accessMode != BrowserAccessMode.SAF_FALLBACK) return
        val treeUri = entry.treeUriString ?: current.activeSafTreeUri ?: return
        val docId = entry.documentId ?: return
        if (current.breadcrumbs.lastOrNull()?.id == docId) return
        val nextCrumbs = current.breadcrumbs + BrowserBreadcrumb(
          id = docId,
          label = entry.displayName,
        )
        loadSafDirectory(
          treeUriString = treeUri,
          documentId = docId,
          nextBreadcrumbs = nextCrumbs,
        )
      }
    }
  }

  suspend fun navigateToBreadcrumb(index: Int) {
    val current = _uiState.value
    if (index !in current.breadcrumbs.indices) return
    val targetCrumbs = current.breadcrumbs.subList(0, index + 1)
    val target = targetCrumbs.last()
    when (current.accessMode) {
      BrowserAccessMode.MANAGE_ALL_FILES -> {
        loadDirectDirectory(
          directoryPath = target.id,
          nextBreadcrumbs = targetCrumbs,
        )
      }

      BrowserAccessMode.SAF_FALLBACK -> {
        val treeUri = current.activeSafTreeUri ?: return
        loadSafDirectory(
          treeUriString = treeUri,
          documentId = target.id,
          nextBreadcrumbs = targetCrumbs,
        )
      }

      BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED -> Unit
    }
  }

  suspend fun navigateUp(): Boolean {
    val current = _uiState.value
    if (current.breadcrumbs.isEmpty()) return false
    if (current.breadcrumbs.size == 1) {
      _uiState.update {
        it.copy(
          activeSafTreeUri = null,
          breadcrumbs = emptyList(),
          entries = emptyList(),
          errorMessage = null,
        )
      }
      return true
    }
    navigateToBreadcrumb(current.breadcrumbs.lastIndex - 1)
    return true
  }

  fun setSortSpec(sortSpec: BrowserSortSpec) {
    _uiState.update { current ->
      current.copy(
        sortSpec = sortSpec,
        entries = sortEntries(current.entries, sortSpec),
      )
    }
  }

  /**
   * Synchronizes Vault visibility with the Browser.
   *
   * Security invariant: Whenever [isUnlocked] is `false`, [BrowserUiState.unlockedVaultItems]
   * is unconditionally cleared to `emptyList()`.
   */
  fun updateVaultVisibility(
    isUnlocked: Boolean,
    items: List<VaultItemRecord>,
  ) {
    _uiState.update { current ->
      if (isUnlocked) {
        current.copy(
          isVaultUnlocked = true,
          unlockedVaultItems = items,
        )
      } else {
        current.copy(
          isVaultUnlocked = false,
          unlockedVaultItems = emptyList(),
        )
      }
    }
  }

  private suspend fun loadDirectDirectory(
    directoryPath: String,
    nextBreadcrumbs: List<BrowserBreadcrumb>,
  ) {
    _uiState.update { it.copy(isLoading = true, errorMessage = null) }
    try {
      val excludedRoots = excludedVaultRootPathsProvider()
      val listed = withContext(ioDispatcher) {
        directDirectoryBrowser.listDirectory(
          directoryPath = directoryPath,
          excludedRootPaths = excludedRoots,
        )
      }
      _uiState.update { current ->
        current.copy(
          activeSafTreeUri = null,
          breadcrumbs = nextBreadcrumbs,
          entries = sortEntries(listed, current.sortSpec),
          isLoading = false,
          errorMessage = null,
        )
      }
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          isLoading = false,
          errorMessage = e.message ?: "Unable to read folder contents.",
        )
      }
    }
  }

  private suspend fun loadSafDirectory(
    treeUriString: String,
    documentId: String,
    nextBreadcrumbs: List<BrowserBreadcrumb>,
  ) {
    _uiState.update { it.copy(isLoading = true, errorMessage = null) }
    try {
      val listed = withContext(ioDispatcher) {
        safTreeBrowser.listChildDocuments(
          treeUriString = treeUriString,
          parentDocumentId = documentId,
        )
      }
      _uiState.update { current ->
        current.copy(
          activeSafTreeUri = treeUriString,
          breadcrumbs = nextBreadcrumbs,
          entries = sortEntries(listed, current.sortSpec),
          isLoading = false,
          errorMessage = null,
        )
      }
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          isLoading = false,
          errorMessage = e.message ?: "Unable to read SAF folder contents.",
        )
      }
    }
  }

  companion object {
    fun resolveAccessMode(status: AllFilesAccessStatus): BrowserAccessMode = when (status) {
      AllFilesAccessStatus.GRANTED -> BrowserAccessMode.MANAGE_ALL_FILES
      AllFilesAccessStatus.REQUIRED -> BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED
      AllFilesAccessStatus.NOT_SUPPORTED -> BrowserAccessMode.SAF_FALLBACK
    }

    internal fun sortEntries(
      entries: List<BrowserEntry>,
      sortSpec: BrowserSortSpec,
    ): List<BrowserEntry> {
      val baseComparator = Comparator<BrowserEntry> { a, b ->
        // Folders-first ordering (`assistant default`).
        if (a.isDirectory != b.isDirectory) {
          return@Comparator if (a.isDirectory) -1 else 1
        }
        val primary = when (sortSpec.field) {
          BrowserSortField.NAME -> a.displayName.lowercase(Locale.ROOT)
            .compareTo(b.displayName.lowercase(Locale.ROOT))
          BrowserSortField.DATE_MODIFIED -> (a.lastModifiedEpochMs ?: 0L)
            .compareTo(b.lastModifiedEpochMs ?: 0L)
          BrowserSortField.SIZE -> (a.sizeBytes ?: 0L)
            .compareTo(b.sizeBytes ?: 0L)
        }
        val directed = if (sortSpec.direction == BrowserSortDirection.ASCENDING) primary else -primary
        if (directed != 0) {
          directed
        } else {
          val nameTie = a.displayName.lowercase(Locale.ROOT)
            .compareTo(b.displayName.lowercase(Locale.ROOT))
          if (nameTie != 0) nameTie else a.pathOrUri.compareTo(b.pathOrUri)
        }
      }
      return entries.sortedWith(baseComparator)
    }
  }
}
