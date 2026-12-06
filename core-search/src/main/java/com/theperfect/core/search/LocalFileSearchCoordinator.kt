package com.theperfect.core.search

import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingModelReadiness
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.ImageEmbeddingProvider
import com.theperfect.core.model.search.IndexCheckpointRecord
import com.theperfect.core.model.search.IndexRunStatus
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.search.SearchMatchType
import com.theperfect.core.model.search.SearchReadinessState
import com.theperfect.core.model.search.TextEmbeddingProvider
import com.theperfect.core.model.search.UnifiedSearchResultItem
import java.io.File
import java.util.Locale

data class LocalSearchSnapshot(
  val readiness: SearchReadinessState,
  val modelReadiness: EmbeddingModelReadiness,
  val results: List<UnifiedSearchResultItem>,
  val indexedFileCount: Int,
  val embeddedFileCount: Int,
  val skippedFileCount: Int,
)

/**
 * Honest on-device search coordinator for Phase S4 Search UI.
 *
 * - Supports local filename matching and indexed OCR text matching without any network calls.
 * - Supports vector similarity search ONLY when [textProvider] (or [imageProvider]) reports
 *   [EmbeddingModelReadiness.READY]; otherwise reports the exact model readiness state
 *   (e.g., `LICENSE_UNVERIFIED_STOP`) and never fabricates results.
 * - Defensively filters vault paths and `the_perfect_vault.db*` from every result list.
 * - Enforces bounded result limits ([HARD_MAX_RESULTS]).
 */
class LocalFileSearchCoordinator(
  private val fileInventoryStore: FileInventoryStore,
  private val ocrTextStore: OcrTextStore,
  private val embeddingIndexStore: EmbeddingIndexStore,
  private val textProvider: TextEmbeddingProvider = LicenseGatedTextEmbeddingProvider(),
  private val imageProvider: ImageEmbeddingProvider = LicenseGatedImageEmbeddingProvider(),
) {

  private val semanticEngine = LocalSemanticSearchEngine(
    fileInventoryStore = fileInventoryStore,
    embeddingIndexStore = embeddingIndexStore,
    textProvider = textProvider,
    imageProvider = imageProvider,
  )

  fun activeModelReadiness(): EmbeddingModelReadiness = textProvider.readiness

  suspend fun search(
    query: String,
    policy: IndexScanPolicy,
    useSemanticMode: Boolean,
    checkpoint: IndexCheckpointRecord?,
    maxResults: Int = DEFAULT_MAX_RESULTS,
  ): LocalSearchSnapshot {
    val limit = maxResults.coerceIn(1, HARD_MAX_RESULTS)
    val normalizedVaultRoots = policy.vaultRootPaths
      .mapNotNull { SemanticEmbeddingIndexer.canonicalPathOrNull(File(it)) }
      .toSet()

    val indexedFileCount = fileInventoryStore.countIndexedFiles()
    val skippedCount = checkpoint?.skippedFilesCount ?: 0
    val isIndexing = checkpoint?.status == IndexRunStatus.RUNNING
    val embeddedFileCount = embeddingIndexStore.countEmbeddedFiles()

    if (useSemanticMode) {
      if (textProvider.readiness != EmbeddingModelReadiness.READY) {
        return LocalSearchSnapshot(
          readiness = SearchReadinessState.NOT_SUPPORTED,
          modelReadiness = textProvider.readiness,
          results = emptyList(),
          indexedFileCount = indexedFileCount,
          embeddedFileCount = embeddedFileCount,
          skippedFileCount = skippedCount,
        )
      }

      val semanticResult = semanticEngine.searchText(
        query = query,
        policy = policy,
        maxResults = limit,
        isIndexingInProgress = isIndexing,
      )
      val hits = semanticResult.hits.map { hit ->
        UnifiedSearchResultItem(
          canonicalPath = hit.canonicalPath,
          displayName = hit.displayName,
          mimeType = hit.mimeType,
          matchType = if (hit.modality == EmbeddingModality.IMAGE) {
            SearchMatchType.IMAGE_EMBEDDING
          } else {
            SearchMatchType.TEXT_EMBEDDING
          },
          score = hit.cosineScore,
        )
      }
      return LocalSearchSnapshot(
        readiness = semanticResult.readiness,
        modelReadiness = semanticResult.modelReadiness,
        results = hits,
        indexedFileCount = semanticResult.indexedFileCount,
        embeddedFileCount = semanticResult.embeddedFileCount,
        skippedFileCount = skippedCount,
      )
    }

    val trimmedQuery = query.trim()
    val readiness = computeLocalReadiness(
      indexedFileCount = indexedFileCount,
      skippedFileCount = skippedCount,
      checkpoint = checkpoint,
    )

    if (trimmedQuery.isEmpty()) {
      return LocalSearchSnapshot(
        readiness = readiness,
        modelReadiness = textProvider.readiness,
        results = emptyList(),
        indexedFileCount = indexedFileCount,
        embeddedFileCount = embeddedFileCount,
        skippedFileCount = skippedCount,
      )
    }

    val needle = trimmedQuery.lowercase(Locale.ROOT)
    val resultsByPath = LinkedHashMap<String, UnifiedSearchResultItem>()

    // 1. Filename matches first (filtered and LIMIT-bounded in store/SQL, defensively vault-excluded).
    var filenameCursor = ""
    while (resultsByPath.size < limit) {
      val remaining = limit - resultsByPath.size
      val candidates = fileInventoryStore.searchByDisplayName(
        query = trimmedQuery,
        limit = remaining,
        afterCanonicalPath = filenameCursor,
      )
      if (candidates.isEmpty()) break
      for (file in candidates) {
        val canonical = SemanticEmbeddingIndexer.canonicalPathOrNull(File(file.canonicalPath))
          ?: file.canonicalPath
        if (SemanticEmbeddingIndexer.isVaultOrDatabasePath(canonical, normalizedVaultRoots)) {
          continue
        }
        if (file.displayName.lowercase(Locale.ROOT).contains(needle)) {
          resultsByPath[file.canonicalPath] = UnifiedSearchResultItem(
            canonicalPath = file.canonicalPath,
            displayName = file.displayName,
            mimeType = file.mimeType,
            matchType = SearchMatchType.FILENAME,
          )
          if (resultsByPath.size >= limit) break
        }
      }
      if (candidates.size < remaining) break
      val nextCursor = candidates.last().canonicalPath
      if (nextCursor <= filenameCursor) break
      filenameCursor = nextCursor
    }

    // 2. Indexed OCR text matches for remaining slots (filtered and LIMIT-bounded, vault-excluded).
    var ocrCursor = ""
    while (resultsByPath.size < limit) {
      val remaining = limit - resultsByPath.size
      val ocrCandidates = ocrTextStore.searchReadyByExtractedText(
        query = trimmedQuery,
        limit = remaining,
        afterCanonicalPath = ocrCursor,
      )
      if (ocrCandidates.isEmpty()) break

      val candidatePaths = ocrCandidates
        .asSequence()
        .filter { it.status == OcrReadinessState.READY && it.canonicalPath !in resultsByPath }
        .filter { ocr ->
          val canonical = SemanticEmbeddingIndexer.canonicalPathOrNull(File(ocr.canonicalPath))
            ?: ocr.canonicalPath
          !SemanticEmbeddingIndexer.isVaultOrDatabasePath(canonical, normalizedVaultRoots)
        }
        .map { it.canonicalPath }
        .toList()

      val filesByPath = if (candidatePaths.isEmpty()) {
        emptyMap()
      } else {
        fileInventoryStore.getIndexedFilesByPaths(candidatePaths).associateBy { it.canonicalPath }
      }

      for (ocr in ocrCandidates) {
        if (resultsByPath.size >= limit) break
        if (ocr.status != OcrReadinessState.READY) continue
        if (ocr.canonicalPath in resultsByPath) continue
        val file = filesByPath[ocr.canonicalPath] ?: continue
        val canonical = SemanticEmbeddingIndexer.canonicalPathOrNull(File(file.canonicalPath))
          ?: file.canonicalPath
        if (SemanticEmbeddingIndexer.isVaultOrDatabasePath(canonical, normalizedVaultRoots)) continue
        val matchIdx = ocr.extractedText.lowercase(Locale.ROOT).indexOf(needle)
        if (matchIdx >= 0) {
          val snippetStart = maxOf(0, matchIdx - 24)
          val snippetEnd = minOf(ocr.extractedText.length, matchIdx + trimmedQuery.length + 48)
          val snippet = ocr.extractedText.substring(snippetStart, snippetEnd).trim()
          resultsByPath[file.canonicalPath] = UnifiedSearchResultItem(
            canonicalPath = file.canonicalPath,
            displayName = file.displayName,
            mimeType = file.mimeType,
            matchType = SearchMatchType.OCR_TEXT,
            matchedSnippet = snippet,
          )
        }
      }

      if (ocrCandidates.size < remaining) break
      val nextCursor = ocrCandidates.last().canonicalPath
      if (nextCursor <= ocrCursor) break
      ocrCursor = nextCursor
    }

    return LocalSearchSnapshot(
      readiness = readiness,
      modelReadiness = textProvider.readiness,
      results = resultsByPath.values.toList(),
      indexedFileCount = indexedFileCount,
      embeddedFileCount = embeddedFileCount,
      skippedFileCount = skippedCount,
    )
  }

  fun computeLocalReadiness(
    indexedFileCount: Int,
    skippedFileCount: Int,
    checkpoint: IndexCheckpointRecord?,
  ): SearchReadinessState = when {
    checkpoint?.status == IndexRunStatus.RUNNING -> SearchReadinessState.INDEXING
    checkpoint?.status == IndexRunStatus.PAUSED -> SearchReadinessState.PARTIALLY_READY
    skippedFileCount > 0 -> SearchReadinessState.PARTIALLY_READY
    indexedFileCount > 0 -> SearchReadinessState.READY
    checkpoint?.status == IndexRunStatus.COMPLETED -> SearchReadinessState.READY
    else -> SearchReadinessState.PARTIALLY_READY
  }

  companion object {
    const val DEFAULT_MAX_RESULTS: Int = 25
    const val HARD_MAX_RESULTS: Int = 100
  }
}
