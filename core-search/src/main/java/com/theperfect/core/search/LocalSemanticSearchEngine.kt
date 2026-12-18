package com.theperfect.core.search

import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingModelReadiness
import com.theperfect.core.model.search.EmbeddingVectorRecord
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.ImageEmbeddingProvider
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.SearchReadinessState
import com.theperfect.core.model.search.SemanticQueryResult
import com.theperfect.core.model.search.SemanticSearchHit
import com.theperfect.core.model.search.TextEmbeddingProvider
import java.io.File

/**
 * Phase S3 brute-force cosine similarity search engine over SQLCipher-stored BLOB vectors.
 *
 * Guarantees:
 * - Strictly bounded result size ([HARD_MAX_RESULTS]) — never allows unbounded materialization.
 * - Defensive vault exclusion: vault paths and `the_perfect_vault.db*` NEVER appear in results.
 * - Honest readiness states ([SearchReadinessState] + [EmbeddingModelReadiness]).
 * - Zero network access.
 */
class LocalSemanticSearchEngine(
  private val fileInventoryStore: FileInventoryStore,
  private val embeddingIndexStore: EmbeddingIndexStore,
  private val textProvider: TextEmbeddingProvider,
  private val imageProvider: ImageEmbeddingProvider = LicenseGatedImageEmbeddingProvider(),
) {

  suspend fun searchText(
    query: String,
    policy: IndexScanPolicy,
    maxResults: Int = DEFAULT_MAX_RESULTS,
    minCosineScore: Float = DEFAULT_MIN_SCORE,
    isIndexingInProgress: Boolean = false,
  ): SemanticQueryResult {
    val boundedLimit = clampResultLimit(maxResults)
    val indexedFiles = fileInventoryStore.getAllIndexedFiles()
    if (textProvider.readiness != EmbeddingModelReadiness.READY) {
      return SemanticQueryResult(
        readiness = SearchReadinessState.NOT_SUPPORTED,
        modelReadiness = textProvider.readiness,
        hits = emptyList(),
        indexedFileCount = indexedFiles.size,
        embeddedFileCount = 0,
      )
    }

    val normalizedQuery = query.trim()
      .takeIf { it.isNotEmpty() }
      ?.let { textProvider.embedText(it) }
      ?.let(VectorMath::l2Normalize)

    return rankVectors(
      queryVector = normalizedQuery,
      expectedModelId = textProvider.modelId,
      expectedDimension = textProvider.vectorDimension,
      modality = EmbeddingModality.TEXT,
      modelReadiness = textProvider.readiness,
      indexedFiles = indexedFiles,
      policy = policy,
      maxResults = boundedLimit,
      minCosineScore = minCosineScore,
      isIndexingInProgress = isIndexingInProgress,
    )
  }

  suspend fun searchImagesByText(
    query: String,
    policy: IndexScanPolicy,
    maxResults: Int = DEFAULT_MAX_RESULTS,
    minCosineScore: Float = DEFAULT_MIN_SCORE,
    isIndexingInProgress: Boolean = false,
  ): SemanticQueryResult {
    val boundedLimit = clampResultLimit(maxResults)
    val indexedImages = fileInventoryStore.getAllIndexedFiles()
      .filter { it.mediaType == IndexableMediaType.IMAGE }

    if (imageProvider.readiness != EmbeddingModelReadiness.READY) {
      return SemanticQueryResult(
        readiness = SearchReadinessState.NOT_SUPPORTED,
        modelReadiness = imageProvider.readiness,
        hits = emptyList(),
        indexedFileCount = indexedImages.size,
        embeddedFileCount = 0,
      )
    }

    val normalizedQuery = query.trim()
      .takeIf { it.isNotEmpty() }
      ?.let { imageProvider.embedImageQueryText(it) }
      ?.let(VectorMath::l2Normalize)

    return rankVectors(
      queryVector = normalizedQuery,
      expectedModelId = imageProvider.modelId,
      expectedDimension = imageProvider.vectorDimension,
      modality = EmbeddingModality.IMAGE,
      modelReadiness = imageProvider.readiness,
      indexedFiles = indexedImages,
      policy = policy,
      maxResults = boundedLimit,
      minCosineScore = minCosineScore,
      isIndexingInProgress = isIndexingInProgress,
    )
  }

  suspend fun searchSimilarImages(
    imageBytes: ByteArray,
    mimeType: String,
    policy: IndexScanPolicy,
    maxResults: Int = DEFAULT_MAX_RESULTS,
    minCosineScore: Float = DEFAULT_MIN_SCORE,
    isIndexingInProgress: Boolean = false,
  ): SemanticQueryResult {
    val boundedLimit = clampResultLimit(maxResults)
    val indexedImages = fileInventoryStore.getAllIndexedFiles()
      .filter { it.mediaType == IndexableMediaType.IMAGE }

    if (imageProvider.readiness != EmbeddingModelReadiness.READY) {
      return SemanticQueryResult(
        readiness = SearchReadinessState.NOT_SUPPORTED,
        modelReadiness = imageProvider.readiness,
        hits = emptyList(),
        indexedFileCount = indexedImages.size,
        embeddedFileCount = 0,
      )
    }

    val normalizedQuery = imageBytes
      .takeIf { it.isNotEmpty() }
      ?.let { imageProvider.embedImageBytes(it, mimeType) }
      ?.let(VectorMath::l2Normalize)

    return rankVectors(
      queryVector = normalizedQuery,
      expectedModelId = imageProvider.modelId,
      expectedDimension = imageProvider.vectorDimension,
      modality = EmbeddingModality.IMAGE,
      modelReadiness = imageProvider.readiness,
      indexedFiles = indexedImages,
      policy = policy,
      maxResults = boundedLimit,
      minCosineScore = minCosineScore,
      isIndexingInProgress = isIndexingInProgress,
    )
  }

  private suspend fun rankVectors(
    queryVector: FloatArray?,
    expectedModelId: String,
    expectedDimension: Int,
    modality: EmbeddingModality,
    modelReadiness: EmbeddingModelReadiness,
    indexedFiles: List<IndexedFileMetadata>,
    policy: IndexScanPolicy,
    maxResults: Int,
    minCosineScore: Float,
    isIndexingInProgress: Boolean,
  ): SemanticQueryResult {
    val normalizedVaultRoots = policy.vaultRootPaths
      .mapNotNull { SemanticEmbeddingIndexer.canonicalPathOrNull(File(it)) }
      .toSet()

    val safeFilesByPath = indexedFiles
      .filter { file ->
        val canonical = SemanticEmbeddingIndexer.canonicalPathOrNull(File(file.canonicalPath))
          ?: file.canonicalPath
        !SemanticEmbeddingIndexer.isVaultOrDatabasePath(canonical, normalizedVaultRoots)
      }
      .associateBy { it.canonicalPath }

    val activeQuery = queryVector?.takeIf { it.size == expectedDimension }
    val embeddedPaths = HashSet<String>()
    val bestHitByFile = HashMap<String, SemanticSearchHit>()

    // Stream stored vectors page by page; never hold the whole modality table in memory.
    embeddingIndexStore.forEachEmbeddingByModality(modality) { record ->
      if (record.modality != modality ||
        record.modelId != expectedModelId ||
        record.vectorDimension != expectedDimension
      ) {
        return@forEachEmbeddingByModality
      }
      val file = safeFilesByPath[record.canonicalPath] ?: return@forEachEmbeddingByModality
      embeddedPaths.add(record.canonicalPath)

      val query = activeQuery ?: return@forEachEmbeddingByModality
      val score = VectorMath.cosineSimilarity(query, record.vector)
      if (score < minCosineScore) return@forEachEmbeddingByModality

      // Aggregate per file by keeping the highest-scoring chunk.
      val existing = bestHitByFile[record.canonicalPath]
      if (existing == null ||
        score > existing.cosineScore ||
        (score == existing.cosineScore && record.chunkIndex < existing.bestChunkIndex)
      ) {
        bestHitByFile[record.canonicalPath] = SemanticSearchHit(
          canonicalPath = file.canonicalPath,
          displayName = file.displayName,
          mimeType = file.mimeType,
          modality = modality,
          bestChunkIndex = record.chunkIndex,
          cosineScore = score,
        )
      }
    }

    val embeddedFileCount = embeddedPaths.size
    val totalSafeFileCount = safeFilesByPath.size
    val readiness = computeHonestReadiness(
      totalFileCount = totalSafeFileCount,
      embeddedFileCount = embeddedFileCount,
      isIndexingInProgress = isIndexingInProgress,
    )

    if (activeQuery == null || embeddedPaths.isEmpty()) {
      return SemanticQueryResult(
        readiness = readiness,
        modelReadiness = modelReadiness,
        hits = emptyList(),
        indexedFileCount = totalSafeFileCount,
        embeddedFileCount = embeddedFileCount,
      )
    }

    val rankedHits = bestHitByFile.values
      .sortedWith(
        compareByDescending<SemanticSearchHit> { it.cosineScore }
          .thenBy { it.canonicalPath }
      )
      .take(maxResults)

    return SemanticQueryResult(
      readiness = readiness,
      modelReadiness = modelReadiness,
      hits = rankedHits,
      indexedFileCount = totalSafeFileCount,
      embeddedFileCount = embeddedFileCount,
    )
  }

  private fun computeHonestReadiness(
    totalFileCount: Int,
    embeddedFileCount: Int,
    isIndexingInProgress: Boolean,
  ): SearchReadinessState = when {
    totalFileCount == 0 -> if (isIndexingInProgress) SearchReadinessState.INDEXING else SearchReadinessState.READY
    embeddedFileCount == 0 -> if (isIndexingInProgress) SearchReadinessState.INDEXING else SearchReadinessState.PARTIALLY_READY
    embeddedFileCount < totalFileCount -> SearchReadinessState.PARTIALLY_READY
    else -> SearchReadinessState.READY
  }

  private fun clampResultLimit(requested: Int): Int {
    require(requested > 0) { "maxResults must be positive." }
    return requested.coerceAtMost(HARD_MAX_RESULTS)
  }

  companion object {
    const val DEFAULT_MAX_RESULTS: Int = 20
    const val HARD_MAX_RESULTS: Int = 100
    const val DEFAULT_MIN_SCORE: Float = -1.0f
  }
}
