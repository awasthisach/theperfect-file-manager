package com.theperfect.feature.search

import com.theperfect.core.model.search.AllFilesAccessStatus
import com.theperfect.core.model.search.EmbeddingModelReadiness
import com.theperfect.core.model.search.IndexPauseReason
import com.theperfect.core.model.search.IndexRunStatus
import com.theperfect.core.model.search.SearchReadinessState
import com.theperfect.core.model.search.UnifiedSearchResultItem

/**
 * Immutable UI state for Phase S4 Search UI and Phase S5 Index Controls.
 *
 * Strictly exposes honest readiness and pause states without overstating unavailable ML capabilities.
 */
data class SearchUiState(
  val query: String = "",
  val readinessState: SearchReadinessState = SearchReadinessState.PARTIALLY_READY,
  val modelReadiness: EmbeddingModelReadiness = EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP,
  val useSemanticMode: Boolean = false,
  val indexedFileCount: Int = 0,
  val processedFilesCount: Int = 0,
  val totalFilesCount: Int = 0,
  val skippedFileCount: Int = 0,
  val embeddedFileCount: Int = 0,
  val indexRunStatus: IndexRunStatus = IndexRunStatus.IDLE,
  val pauseReason: IndexPauseReason = IndexPauseReason.NONE,
  val excludedFolders: List<String> = emptyList(),
  val results: List<UnifiedSearchResultItem> = emptyList(),
  val isSearching: Boolean = false,
  val hasSearched: Boolean = false,
  val errorMessage: String? = null,
  val isIndexStoreWired: Boolean = false,
  val allFilesAccessStatus: AllFilesAccessStatus = AllFilesAccessStatus.GRANTED,
) {
  /**
   * Semantic / vector search toggle is strictly disabled whenever no license-approved on-device
   * embedding model is READY (Phase S4 requirement #3 & S-3 legal gate).
   */
  val isSemanticSearchEnabled: Boolean
    get() = modelReadiness == EmbeddingModelReadiness.READY

  /**
   * Machine-readable honest reason explaining why semantic/vector search is disabled, or null
   * when a verified model is READY.
   */
  val semanticDisabledReasonCode: EmbeddingModelReadiness?
    get() = modelReadiness.takeUnless { it == EmbeddingModelReadiness.READY }

  /**
   * True whenever all-files storage access is not granted (API 30+ REQUIRED or API 26-29 NOT_SUPPORTED).
   */
  val requiresAllFilesAccessPermission: Boolean
    get() = allFilesAccessStatus != AllFilesAccessStatus.GRANTED

  /**
   * Start / Resume indexing is enabled only when a real or test index store is wired AND
   * all-files access has been granted.
   */
  val isStartOrResumeEnabled: Boolean
    get() = isIndexStoreWired && allFilesAccessStatus == AllFilesAccessStatus.GRANTED

  /**
   * Pause indexing is enabled only when an index store is wired and indexing is actively running.
   */
  val isPauseEnabled: Boolean
    get() = isIndexStoreWired && indexRunStatus == IndexRunStatus.RUNNING
}
