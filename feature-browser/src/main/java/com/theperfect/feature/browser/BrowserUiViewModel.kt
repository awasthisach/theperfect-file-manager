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
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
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
  private val accessGeneration = AtomicLong(0L)
  private val listingGeneration = AtomicLong(0L)
  private val userListingGeneration = AtomicLong(0L)
  private val activeRequestTreeUri = AtomicReference<String?>(null)
  private val grantStoreLock = Any()
  private val grantRemovalVersions = HashMap<String, Long>()
  // Fences refresh reconciliation against a picker/removal that starts after its snapshot.
  private val grantMutationVersions = HashMap<String, Long>()

  suspend fun refreshAccessStatus() {
    val accessGen = accessGeneration.incrementAndGet()
    val loadGen = invalidatePendingListings()
    val status = allFilesAccessGate.currentStatus()
    val mode = resolveAccessMode(status)
    when (mode) {
      BrowserAccessMode.MANAGE_ALL_FILES -> {
        val volumes = withContext(ioDispatcher) {
          storageVolumeProvider.getVolumes().filter { it.isMounted }
        }
        _uiState.update { current ->
          if (!isAccessCurrent(accessGen, mode)) return@update current
          if (current.accessMode == mode && listingGeneration.get() != loadGen) {
            current.copy(
              allFilesAccessStatus = status,
              volumes = volumes,
              safGrants = emptyList(),
            )
          } else {
            val preserveDir = current.accessMode == BrowserAccessMode.MANAGE_ALL_FILES &&
              current.breadcrumbs.isNotEmpty()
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
      }

      BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED -> {
        _uiState.update { current ->
          if (!isAccessCurrent(accessGen, mode)) return@update current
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
          val (saved, mutationSnapshot) = synchronized(grantStoreLock) {
            val grants = safTreeGrantStore.readGrants()
            grants to grants.associate { grant ->
              grant.treeUriString to (grantMutationVersions[grant.treeUriString] ?: 0L)
            }
          }
          val active = safTreeBrowser.reconcilePersistedGrantUris(saved)
          val activeUris = active.map { it.treeUriString }.toSet()
          synchronized(grantStoreLock) {
            saved.filterNot { it.treeUriString in activeUris }.forEach { revoked ->
              val uri = revoked.treeUriString
              // A picker/removal that began after this refresh snapshot owns the newer decision.
              if ((grantMutationVersions[uri] ?: 0L) == (mutationSnapshot[uri] ?: 0L)) {
                bumpGrantRemovalVersionLocked(uri)
                safTreeGrantStore.removeGrant(uri)
              }
            }
          }
          active
        }
        _uiState.update { current ->
          if (!isAccessCurrent(accessGen, mode)) return@update current
          val currentTree = current.activeSafTreeUri
          val treeStillActive = currentTree != null &&
            reconciledGrants.any { it.treeUriString == currentTree }
          if (current.accessMode == mode && listingGeneration.get() != loadGen) {
            val clearRevokedActive = currentTree != null && !treeStillActive
            current.copy(
              allFilesAccessStatus = status,
              volumes = emptyList(),
              safGrants = reconciledGrants,
              activeSafTreeUri = if (clearRevokedActive) null else current.activeSafTreeUri,
              breadcrumbs = if (clearRevokedActive) emptyList() else current.breadcrumbs,
              entries = if (clearRevokedActive) emptyList() else current.entries,
              // This refresh invalidated only requests that predated it. A newer listing
              // may have started while reconciliation was suspended; preserve its loading state.
              isLoading = current.isLoading,
              errorMessage = current.errorMessage,
            )
          } else {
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
    val startAccessGen = accessGeneration.get()
    val startRemoveVersion = synchronized(grantStoreLock) {
      grantMutationVersions[treeUriString] = (grantMutationVersions[treeUriString] ?: 0L) + 1L
      grantRemovalVersions[treeUriString] ?: 0L
    }
    val startUserListingGen = userListingGeneration.incrementAndGet()
    var activeAccessGen = startAccessGen
    var activeListingGen = adoptListingRequest(treeUriString)
    if (!updateIfListingCurrent(activeListingGen, activeAccessGen, BrowserAccessMode.SAF_FALLBACK) {
        it.copy(isLoading = true, errorMessage = null)
      }
    ) {
      return
    }
    try {
      val label = withContext(ioDispatcher) {
        displayLabelOverride?.trim()?.takeIf { it.isNotEmpty() }
          ?: safTreeBrowser.resolveTreeLabel(treeUriString)
      }
      if (userListingGeneration.get() != startUserListingGen) return
      if (getGrantRemovalVersion(treeUriString) != startRemoveVersion) return
      if (resolveAccessMode(allFilesAccessGate.currentStatus()) != BrowserAccessMode.SAF_FALLBACK) {
        return
      }
      val grant = SafTreeGrant(
        treeUriString = treeUriString,
        displayLabel = label,
        grantedAtEpochMs = clockEpochMs(),
      )
      val accessChanged = accessGeneration.get() != startAccessGen
      if (accessChanged) {
        // An access refresh ran while resolving the label (e.g., ON_RESUME after picker return).
        // Verify with the system that the persistable permission is actually held before keeping it.
        val stillPermitted = withContext(ioDispatcher) {
          safTreeBrowser.reconcilePersistedGrantUris(listOf(grant))
            .any { it.treeUriString == treeUriString }
        }
        if (!stillPermitted) {
          updateIfListingCurrent(activeListingGen, activeAccessGen, BrowserAccessMode.SAF_FALLBACK) {
            it.copy(isLoading = false)
          }
          return
        }
      }
      val persisted = withContext(ioDispatcher) {
        synchronized(grantStoreLock) {
          if ((grantRemovalVersions[treeUriString] ?: 0L) != startRemoveVersion) {
            return@synchronized false
          }
          if (userListingGeneration.get() != startUserListingGen) {
            return@synchronized false
          }
          if (resolveAccessMode(allFilesAccessGate.currentStatus()) != BrowserAccessMode.SAF_FALLBACK) {
            return@synchronized false
          }
          safTreeGrantStore.saveGrant(grant)
          true
        }
      }
      if (!persisted) return
      // A refresh may start after accessChanged was sampled but before saveGrant completes.
      // Recheck after the write: if refresh began before the write, its earlier store snapshot
      // may not contain this grant, so the picker must re-adopt the current access generation.
      val postPersistAccessGen = accessGeneration.get()
      if (postPersistAccessGen != activeAccessGen &&
        userListingGeneration.get() == startUserListingGen &&
        getGrantRemovalVersion(treeUriString) == startRemoveVersion &&
        (activeRequestTreeUri.get() == null || activeRequestTreeUri.get() == treeUriString)
      ) {
        val stillPermitted = withContext(ioDispatcher) {
          safTreeBrowser.reconcilePersistedGrantUris(listOf(grant))
            .any { it.treeUriString == treeUriString }
        }
        if (!stillPermitted) return
        activeAccessGen = accessGeneration.get()
        if (userListingGeneration.get() == startUserListingGen &&
          getGrantRemovalVersion(treeUriString) == startRemoveVersion &&
          (activeRequestTreeUri.get() == null || activeRequestTreeUri.get() == treeUriString)
        ) {
          activeListingGen = adoptListingRequest(treeUriString)
        } else {
          return
        }
      }
      if (!isListingCurrent(activeListingGen, activeAccessGen, BrowserAccessMode.SAF_FALLBACK)) {
        return
      }
      val updatedGrants = withContext(ioDispatcher) {
        synchronized(grantStoreLock) { safTreeGrantStore.readGrants() }
      }
      var committedRequest = adoptCommittedPickIfNeeded(
        grant = grant,
        userListingGen = startUserListingGen,
        removalVersion = startRemoveVersion,
        listingGen = activeListingGen,
        accessGen = activeAccessGen,
      ) ?: return
      if (!updateIfListingCurrent(
          committedRequest.first,
          committedRequest.second,
          BrowserAccessMode.SAF_FALLBACK,
        ) { it.copy(safGrants = updatedGrants, errorMessage = null) }
      ) {
        committedRequest = adoptCommittedPickIfNeeded(
          grant = grant,
          userListingGen = startUserListingGen,
          removalVersion = startRemoveVersion,
          listingGen = committedRequest.first,
          accessGen = committedRequest.second,
        ) ?: return
        if (!updateIfListingCurrent(
            committedRequest.first,
            committedRequest.second,
            BrowserAccessMode.SAF_FALLBACK,
          ) { it.copy(safGrants = updatedGrants, errorMessage = null) }
        ) return
      }
      activeListingGen = committedRequest.first
      activeAccessGen = committedRequest.second
      openSafGrantInternal(
        grant,
        activeListingGen,
        activeAccessGen,
        committedPickUserListingGen = startUserListingGen,
        committedPickRemovalVersion = startRemoveVersion,
      )
    } catch (e: CancellationException) {
      updateIfListingCurrent(activeListingGen, activeAccessGen, BrowserAccessMode.SAF_FALLBACK) {
        it.copy(isLoading = false)
      }
      throw e
    } catch (e: Exception) {
      updateIfListingCurrent(activeListingGen, activeAccessGen, BrowserAccessMode.SAF_FALLBACK) {
        it.copy(
          isLoading = false,
          errorMessage = e.message ?: "Unable to open selected folder.",
        )
      }
    }
  }

  suspend fun openSafGrant(grant: SafTreeGrant) {
    if (_uiState.value.accessMode != BrowserAccessMode.SAF_FALLBACK) return
    val accessGen = accessGeneration.get()
    val listingGen = beginListingRequest(grant.treeUriString)
    openSafGrantInternal(grant, listingGen, accessGen)
  }

  private suspend fun openSafGrantInternal(
    grant: SafTreeGrant,
    listingGen: Long,
    accessGen: Long,
    committedPickUserListingGen: Long? = null,
    committedPickRemovalVersion: Long? = null,
  ) {
    var activeListingGen = listingGen
    var activeAccessGen = accessGen
    if (!updateIfListingCurrent(activeListingGen, activeAccessGen, BrowserAccessMode.SAF_FALLBACK) {
        it.copy(isLoading = true, errorMessage = null)
      }
    ) {
      return
    }
    try {
      val rootDocId = withContext(ioDispatcher) {
        safTreeBrowser.resolveRootDocumentId(grant.treeUriString)
      }
      if (!isListingCurrent(activeListingGen, activeAccessGen, BrowserAccessMode.SAF_FALLBACK)) {
        val userGen = committedPickUserListingGen ?: return
        val removalVersion = committedPickRemovalVersion ?: return
        val adopted = adoptCommittedPickIfNeeded(
          grant = grant,
          userListingGen = userGen,
          removalVersion = removalVersion,
          listingGen = activeListingGen,
          accessGen = activeAccessGen,
        ) ?: return
        activeListingGen = adopted.first
        activeAccessGen = adopted.second
      }
      if (rootDocId.isNullOrBlank()) {
        updateIfListingCurrent(activeListingGen, activeAccessGen, BrowserAccessMode.SAF_FALLBACK) {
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
        existingListingGen = activeListingGen,
        existingAccessGen = activeAccessGen,
        committedPickUserListingGen = committedPickUserListingGen,
        committedPickRemovalVersion = committedPickRemovalVersion,
      )
    } catch (e: CancellationException) {
      updateIfListingCurrent(activeListingGen, activeAccessGen, BrowserAccessMode.SAF_FALLBACK) {
        it.copy(isLoading = false)
      }
      throw e
    } catch (e: Exception) {
      updateIfListingCurrent(activeListingGen, activeAccessGen, BrowserAccessMode.SAF_FALLBACK) {
        it.copy(
          isLoading = false,
          errorMessage = e.message ?: "Unable to open SAF folder.",
        )
      }
    }
  }

  suspend fun removeSafGrant(treeUriString: String) {
    val removeAccessGen = accessGeneration.get()
    var invalidatedGen: Long? = null
    if (activeRequestTreeUri.get() == treeUriString || _uiState.value.activeSafTreeUri == treeUriString) {
      invalidatedGen = invalidatePendingListings(isUserAction = true)
    }
    withContext(ioDispatcher) {
      synchronized(grantStoreLock) {
        grantMutationVersions[treeUriString] = (grantMutationVersions[treeUriString] ?: 0L) + 1L
        bumpGrantRemovalVersionLocked(treeUriString)
        safTreeGrantStore.removeGrant(treeUriString)
      }
    }
    val remaining = withContext(ioDispatcher) {
      synchronized(grantStoreLock) { safTreeGrantStore.readGrants() }
    }
    if (activeRequestTreeUri.get() == treeUriString) {
      invalidatedGen = invalidatePendingListings(isUserAction = true)
    }
    _uiState.update { current ->
      val clearActive = current.activeSafTreeUri == treeUriString ||
        (invalidatedGen != null && listingGeneration.get() == invalidatedGen)
      val shouldUpdateGrants = accessGeneration.get() == removeAccessGen
      current.copy(
        safGrants = if (shouldUpdateGrants) remaining else current.safGrants,
        activeSafTreeUri = if (clearActive) null else current.activeSafTreeUri,
        breadcrumbs = if (clearActive) emptyList() else current.breadcrumbs,
        entries = if (clearActive) emptyList() else current.entries,
        isLoading = if (clearActive) false else current.isLoading,
        errorMessage = if (clearActive) null else current.errorMessage,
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
      invalidatePendingListings(isUserAction = true)
      _uiState.update {
        it.copy(
          activeSafTreeUri = null,
          breadcrumbs = emptyList(),
          entries = emptyList(),
          isLoading = false,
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
    val accessGen = accessGeneration.get()
    val listingGen = beginListingRequest(null)
    if (!updateIfListingCurrent(listingGen, accessGen, BrowserAccessMode.MANAGE_ALL_FILES) {
        it.copy(isLoading = true, errorMessage = null)
      }
    ) {
      return
    }
    try {
      val excludedRoots = excludedVaultRootPathsProvider()
      val listed = withContext(ioDispatcher) {
        directDirectoryBrowser.listDirectory(
          directoryPath = directoryPath,
          excludedRootPaths = excludedRoots,
        )
      }
      updateIfListingCurrent(listingGen, accessGen, BrowserAccessMode.MANAGE_ALL_FILES) { current ->
        current.copy(
          activeSafTreeUri = null,
          breadcrumbs = nextBreadcrumbs,
          entries = sortEntries(listed, current.sortSpec),
          isLoading = false,
          errorMessage = null,
        )
      }
    } catch (e: CancellationException) {
      updateIfListingCurrent(listingGen, accessGen, BrowserAccessMode.MANAGE_ALL_FILES) {
        it.copy(isLoading = false)
      }
      throw e
    } catch (e: Exception) {
      updateIfListingCurrent(listingGen, accessGen, BrowserAccessMode.MANAGE_ALL_FILES) {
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
    existingListingGen: Long? = null,
    existingAccessGen: Long? = null,
    committedPickUserListingGen: Long? = null,
    committedPickRemovalVersion: Long? = null,
  ) {
    var accessGen = existingAccessGen ?: accessGeneration.get()
    var listingGen = existingListingGen ?: beginListingRequest(treeUriString)
    if (!updateIfListingCurrent(listingGen, accessGen, BrowserAccessMode.SAF_FALLBACK) {
        it.copy(isLoading = true, errorMessage = null)
      }
    ) {
      val userGen = committedPickUserListingGen ?: return
      val removalVersion = committedPickRemovalVersion ?: return
      val adopted = adoptCommittedPickIfNeeded(
        grant = SafTreeGrant(
          treeUriString,
          nextBreadcrumbs.firstOrNull()?.label.orEmpty(),
          clockEpochMs(),
        ),
        userListingGen = userGen,
        removalVersion = removalVersion,
        listingGen = listingGen,
        accessGen = accessGen,
      ) ?: return
      listingGen = adopted.first
      accessGen = adopted.second
      if (!updateIfListingCurrent(listingGen, accessGen, BrowserAccessMode.SAF_FALLBACK) {
          it.copy(isLoading = true, errorMessage = null)
        }
      ) return
    }
    try {
      val listed = withContext(ioDispatcher) {
        safTreeBrowser.listChildDocuments(
          treeUriString = treeUriString,
          parentDocumentId = documentId,
        )
      }
      if (!isListingCurrent(listingGen, accessGen, BrowserAccessMode.SAF_FALLBACK)) {
        val userGen = committedPickUserListingGen ?: return
        val removalVersion = committedPickRemovalVersion ?: return
        val adopted = adoptCommittedPickIfNeeded(
          grant = SafTreeGrant(treeUriString, nextBreadcrumbs.firstOrNull()?.label.orEmpty(), clockEpochMs()),
          userListingGen = userGen,
          removalVersion = removalVersion,
          listingGen = listingGen,
          accessGen = accessGen,
        ) ?: return
        listingGen = adopted.first
        accessGen = adopted.second
      }
      val publishListing = {
        updateIfListingCurrent(listingGen, accessGen, BrowserAccessMode.SAF_FALLBACK) { current ->
          current.copy(
            activeSafTreeUri = treeUriString,
            breadcrumbs = nextBreadcrumbs,
            entries = sortEntries(listed, current.sortSpec),
            isLoading = false,
            errorMessage = null,
          )
        }
      }
      val committedRemovalVersion = committedPickRemovalVersion
      if (committedRemovalVersion == null) {
        publishListing()
      } else {
        // Serialize the final committed-picker publication with grant removal/revocation.
        // A refresh can re-adopt this listing while its grant is still present, then remove
        // the grant before the child query completes.
        synchronized(grantStoreLock) {
          if ((grantRemovalVersions[treeUriString] ?: 0L) == committedRemovalVersion) {
            publishListing()
          } else {
            updateIfListingCurrent(listingGen, accessGen, BrowserAccessMode.SAF_FALLBACK) {
              it.copy(isLoading = false)
            }
          }
        }
      }
    } catch (e: CancellationException) {
      updateIfListingCurrent(listingGen, accessGen, BrowserAccessMode.SAF_FALLBACK) {
        it.copy(isLoading = false)
      }
      throw e
    } catch (e: Exception) {
      updateIfListingCurrent(listingGen, accessGen, BrowserAccessMode.SAF_FALLBACK) {
        it.copy(
          isLoading = false,
          errorMessage = e.message ?: "Unable to read SAF folder contents.",
        )
      }
    }
  }

  private suspend fun adoptCommittedPickIfNeeded(
    grant: SafTreeGrant,
    userListingGen: Long,
    removalVersion: Long,
    listingGen: Long,
    accessGen: Long,
  ): Pair<Long, Long>? {
    if (isListingCurrent(listingGen, accessGen, BrowserAccessMode.SAF_FALLBACK)) {
      return listingGen to accessGen
    }
    if (userListingGeneration.get() != userListingGen ||
      getGrantRemovalVersion(grant.treeUriString) != removalVersion ||
      resolveAccessMode(allFilesAccessGate.currentStatus()) != BrowserAccessMode.SAF_FALLBACK
    ) return null
    val activeTree = activeRequestTreeUri.get()
    if (activeTree != null && activeTree != grant.treeUriString) return null
    val stillPermitted = withContext(ioDispatcher) {
      safTreeBrowser.reconcilePersistedGrantUris(listOf(grant))
        .any { it.treeUriString == grant.treeUriString }
    }
    if (!stillPermitted ||
      userListingGeneration.get() != userListingGen ||
      getGrantRemovalVersion(grant.treeUriString) != removalVersion ||
      resolveAccessMode(allFilesAccessGate.currentStatus()) != BrowserAccessMode.SAF_FALLBACK
    ) return null
    val activeTreeAfterCheck = activeRequestTreeUri.get()
    if (activeTreeAfterCheck != null && activeTreeAfterCheck != grant.treeUriString) return null
    val nextAccessGen = accessGeneration.get()
    val nextListingGen = adoptListingRequest(grant.treeUriString)
    return if (isListingCurrent(nextListingGen, nextAccessGen, BrowserAccessMode.SAF_FALLBACK)) {
      nextListingGen to nextAccessGen
    } else null
  }

  private fun beginListingRequest(treeUriString: String?): Long {
    userListingGeneration.incrementAndGet()
    return adoptListingRequest(treeUriString)
  }

  private fun adoptListingRequest(treeUriString: String?): Long {
    activeRequestTreeUri.set(treeUriString)
    return listingGeneration.incrementAndGet()
  }

  private fun invalidatePendingListings(isUserAction: Boolean = false): Long {
    if (isUserAction) {
      userListingGeneration.incrementAndGet()
    }
    activeRequestTreeUri.set(null)
    return listingGeneration.incrementAndGet()
  }

  private fun getGrantRemovalVersion(treeUriString: String): Long =
    synchronized(grantStoreLock) { grantRemovalVersions[treeUriString] ?: 0L }

  private fun bumpGrantRemovalVersionLocked(treeUriString: String) {
    grantRemovalVersions[treeUriString] = (grantRemovalVersions[treeUriString] ?: 0L) + 1L
  }

  private fun isAccessCurrent(
    accessGen: Long,
    expectedMode: BrowserAccessMode,
  ): Boolean =
    accessGeneration.get() == accessGen &&
      resolveAccessMode(allFilesAccessGate.currentStatus()) == expectedMode

  private fun isListingCurrent(
    listingGen: Long,
    accessGen: Long,
    expectedMode: BrowserAccessMode,
  ): Boolean =
    listingGeneration.get() == listingGen &&
      accessGeneration.get() == accessGen &&
      resolveAccessMode(allFilesAccessGate.currentStatus()) == expectedMode

  private fun updateIfListingCurrent(
    listingGen: Long,
    accessGen: Long,
    expectedMode: BrowserAccessMode,
    transform: (BrowserUiState) -> BrowserUiState,
  ): Boolean {
    var applied = false
    _uiState.update { current ->
      if (!isListingCurrent(listingGen, accessGen, expectedMode)) {
        applied = false
        current
      } else {
        applied = true
        transform(current)
      }
    }
    return applied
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
