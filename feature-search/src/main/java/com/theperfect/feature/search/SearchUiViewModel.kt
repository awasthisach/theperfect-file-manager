package com.theperfect.feature.search

import com.theperfect.core.model.search.AllFilesAccessGate
import com.theperfect.core.model.search.AllFilesAccessStatus
import com.theperfect.core.model.search.EmbeddingModelReadiness
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.IndexPauseReason
import com.theperfect.core.model.search.IndexRunStatus
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.SearchReadinessState
import com.theperfect.core.search.LocalFileSearchCoordinator
import com.theperfect.core.search.ResumableIndexController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Pure Kotlin stateful ViewModel/controller for Phase S4 Search UI & Phase S5 Index Controls.
 *
 * Uses manual constructor injection (ADR-0001, zero Hilt) and exposes a single [StateFlow]
 * testable directly on the JVM with fake stores and deterministic providers.
 */
class SearchUiViewModel(
  private val searchCoordinator: LocalFileSearchCoordinator,
  private val indexController: ResumableIndexController,
  private val indexControlStore: IndexControlStore,
  private val basePolicyProvider: () -> IndexScanPolicy,
  private val clockEpochMs: () -> Long = System::currentTimeMillis,
  private val isIndexStoreWired: Boolean = false,
  private val allFilesAccessGate: AllFilesAccessGate = AllFilesAccessGate { AllFilesAccessStatus.GRANTED },
) {
  private val _uiState = MutableStateFlow(
    SearchUiState(
      modelReadiness = searchCoordinator.activeModelReadiness(),
      isIndexStoreWired = isIndexStoreWired,
      allFilesAccessStatus = allFilesAccessGate.currentStatus(),
    )
  )
  val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

  fun refreshAllFilesAccessStatus(): AllFilesAccessStatus {
    val status = allFilesAccessGate.currentStatus()
    _uiState.update { it.copy(allFilesAccessStatus = status) }
    return status
  }

  fun onQueryChanged(newQuery: String) {
    _uiState.update { it.copy(query = newQuery, errorMessage = null) }
  }

  /**
   * Attempts to enable or disable vector search mode.
   * Refuses to enable vector mode if [EmbeddingModelReadiness] is not [EmbeddingModelReadiness.READY].
   */
  fun setSemanticMode(enabled: Boolean) {
    val currentModelReadiness = searchCoordinator.activeModelReadiness()
    if (enabled && currentModelReadiness != EmbeddingModelReadiness.READY) {
      _uiState.update {
        it.copy(
          modelReadiness = currentModelReadiness,
          useSemanticMode = false,
          readinessState = SearchReadinessState.NOT_SUPPORTED,
        )
      }
      return
    }
    _uiState.update {
      it.copy(
        modelReadiness = currentModelReadiness,
        useSemanticMode = enabled,
        errorMessage = null,
      )
    }
  }

  suspend fun refreshStatus() {
    refreshAllFilesAccessStatus()
    try {
      val checkpoint = indexControlStore.getCheckpoint()
      val excluded = indexControlStore.getExcludedFolders().map { it.canonicalPath }
      val snapshot = searchCoordinator.search(
        query = "",
        policy = effectivePolicy(excluded),
        useSemanticMode = _uiState.value.useSemanticMode,
        checkpoint = checkpoint,
      )

      _uiState.update { current ->
        current.copy(
          readinessState = snapshot.readiness,
          modelReadiness = snapshot.modelReadiness,
          useSemanticMode = current.useSemanticMode &&
            snapshot.modelReadiness == EmbeddingModelReadiness.READY,
          indexedFileCount = snapshot.indexedFileCount,
          processedFilesCount = checkpoint?.processedFilesCount ?: snapshot.indexedFileCount,
          totalFilesCount = checkpoint?.totalFilesCount ?: snapshot.indexedFileCount,
          skippedFileCount = snapshot.skippedFileCount,
          embeddedFileCount = snapshot.embeddedFileCount,
          indexRunStatus = checkpoint?.status ?: IndexRunStatus.IDLE,
          pauseReason = checkpoint?.pauseReason ?: IndexPauseReason.NONE,
          excludedFolders = excluded,
          errorMessage = null,
        )
      }
    } catch (e: Exception) {
      _uiState.update {
        it.copy(errorMessage = e.message ?: "Unable to read local index status.")
      }
    }
  }

  suspend fun submitSearch() {
    val current = _uiState.value
    val modelReadiness = searchCoordinator.activeModelReadiness()
    val effectiveSemanticMode = current.useSemanticMode &&
      modelReadiness == EmbeddingModelReadiness.READY

    _uiState.update {
      it.copy(
        isSearching = true,
        errorMessage = null,
        modelReadiness = modelReadiness,
        useSemanticMode = effectiveSemanticMode,
      )
    }

    try {
      val checkpoint = indexControlStore.getCheckpoint()
      val excluded = indexControlStore.getExcludedFolders().map { it.canonicalPath }
      val snapshot = searchCoordinator.search(
        query = current.query,
        policy = effectivePolicy(excluded),
        useSemanticMode = effectiveSemanticMode,
        checkpoint = checkpoint,
      )

      _uiState.update { state ->
        state.copy(
          readinessState = snapshot.readiness,
          modelReadiness = snapshot.modelReadiness,
          results = snapshot.results,
          indexedFileCount = snapshot.indexedFileCount,
          processedFilesCount = checkpoint?.processedFilesCount ?: snapshot.indexedFileCount,
          totalFilesCount = checkpoint?.totalFilesCount ?: snapshot.indexedFileCount,
          skippedFileCount = snapshot.skippedFileCount,
          embeddedFileCount = snapshot.embeddedFileCount,
          indexRunStatus = checkpoint?.status ?: IndexRunStatus.IDLE,
          pauseReason = checkpoint?.pauseReason ?: IndexPauseReason.NONE,
          excludedFolders = excluded,
          isSearching = false,
          hasSearched = true,
          errorMessage = null,
        )
      }
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          isSearching = false,
          hasSearched = true,
          results = emptyList(),
          errorMessage = e.message ?: "Local search failed.",
        )
      }
    }
  }

  suspend fun startOrResumeIndexing() {
    val accessStatus = refreshAllFilesAccessStatus()
    if (accessStatus != AllFilesAccessStatus.GRANTED) return
    if (!isIndexStoreWired) return
    indexController.clearPauseRequest()
    _uiState.update {
      it.copy(
        readinessState = SearchReadinessState.INDEXING,
        indexRunStatus = IndexRunStatus.RUNNING,
        pauseReason = IndexPauseReason.NONE,
        errorMessage = null,
      )
    }

    try {
      val result = indexController.runOrResume(
        basePolicy = basePolicyProvider(),
        nowEpochMs = clockEpochMs(),
      )
      refreshStatus()
      _uiState.update { state ->
        state.copy(
          indexRunStatus = result.status,
          pauseReason = result.pauseReason,
          processedFilesCount = result.processedFilesCount,
          totalFilesCount = result.totalFilesCount,
          skippedFileCount = result.skippedCount,
        )
      }
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          indexRunStatus = IndexRunStatus.FAILED,
          errorMessage = e.message ?: "Indexing interrupted.",
        )
      }
    }
  }

  fun requestPauseIndexing() {
    if (!isIndexStoreWired) return
    indexController.requestPause()
    _uiState.update {
      it.copy(
        indexRunStatus = IndexRunStatus.PAUSED,
        pauseReason = IndexPauseReason.USER_REQUESTED,
        readinessState = SearchReadinessState.PARTIALLY_READY,
      )
    }
  }

  suspend fun addExcludedFolder(folderPath: String) {
    val trimmed = folderPath.trim()
    if (trimmed.isEmpty()) {
      _uiState.update { it.copy(errorMessage = "Folder path cannot be empty.") }
      return
    }
    try {
      indexController.addExcludedFolder(folderPath = trimmed, nowEpochMs = clockEpochMs())
      refreshStatus()
    } catch (e: Exception) {
      _uiState.update { it.copy(errorMessage = e.message ?: "Unable to exclude folder.") }
    }
  }

  suspend fun removeExcludedFolder(folderPath: String) {
    try {
      indexController.removeExcludedFolder(folderPath)
      refreshStatus()
    } catch (e: Exception) {
      _uiState.update { it.copy(errorMessage = e.message ?: "Unable to remove excluded folder.") }
    }
  }

  suspend fun deleteEntireIndex() {
    try {
      indexController.deleteEntireIndex()
      _uiState.update { current ->
        current.copy(
          results = emptyList(),
          hasSearched = false,
          indexedFileCount = 0,
          processedFilesCount = 0,
          totalFilesCount = 0,
          skippedFileCount = 0,
          embeddedFileCount = 0,
          indexRunStatus = IndexRunStatus.IDLE,
          pauseReason = IndexPauseReason.NONE,
          readinessState = SearchReadinessState.PARTIALLY_READY,
          errorMessage = null,
        )
      }
    } catch (e: Exception) {
      _uiState.update { it.copy(errorMessage = e.message ?: "Unable to delete local index.") }
    }
  }

  private fun effectivePolicy(excludedFolders: List<String>): IndexScanPolicy {
    val base = basePolicyProvider()
    return base.copy(excludedFolderPaths = base.excludedFolderPaths + excludedFolders)
  }
}
