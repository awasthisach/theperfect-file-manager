package com.theperfect.core.model.search

import kotlinx.coroutines.flow.Flow

/**
 * Embedding modality supported by the on-device semantic index (Phase S3).
 */
enum class EmbeddingModality {
  TEXT,
  IMAGE,
}

/**
 * Honest runtime readiness for an on-device embedding provider.
 * Never fakes readiness or falls back to hash/heuristic vectors when no license-verified
 * model asset is configured (S-3 human legal gate & Do-Not-Carry list).
 */
enum class EmbeddingModelReadiness {
  READY,
  LICENSE_UNVERIFIED_STOP,
  MODEL_ASSET_MISSING,
  FAILED,
  NOT_SUPPORTED,
}

/**
 * Optional image-embedding extension of [EmbeddingProvider] for Phase S3 image search by meaning.
 * Text-to-image cross-modal queries use [embedImageQueryText] when supported by a shared text/image
 * embedding space; otherwise image queries return null honestly.
 */
interface ImageEmbeddingProvider {
  val providerId: String
  val modelId: String
  val vectorDimension: Int
  val readiness: EmbeddingModelReadiness

  suspend fun embedImageBytes(
    imageBytes: ByteArray,
    mimeType: String,
  ): FloatArray?

  suspend fun embedImageQueryText(query: String): FloatArray? = null
}

/**
 * Extended contract for an on-device text embedding provider carrying explicit model identity and
 * honest [EmbeddingModelReadiness].
 */
interface TextEmbeddingProvider : EmbeddingProvider {
  val modelId: String
  val readiness: EmbeddingModelReadiness
}

/**
 * Persisted vector row stored as an IEEE-754 BLOB in the encrypted SQLCipher database (Room v5).
 * One row per (canonicalPath, chunkIndex, modality); long text produces multiple chunk rows.
 */
data class EmbeddingVectorRecord(
  val canonicalPath: String,
  val chunkIndex: Int,
  val modality: EmbeddingModality,
  val modelId: String,
  val vector: FloatArray,
  val sourceSizeBytes: Long,
  val sourceLastModifiedEpochMs: Long,
  val updatedAtEpochMs: Long,
) {
  init {
    require(canonicalPath.isNotBlank()) { "canonicalPath must not be blank." }
    require(chunkIndex >= 0) { "chunkIndex must be non-negative." }
    require(modelId.isNotBlank()) { "modelId must not be blank." }
    require(vector.isNotEmpty()) { "vector must not be empty." }
    require(sourceSizeBytes >= 0L) { "sourceSizeBytes must be non-negative." }
    require(vector.all { it.isFinite() }) { "vector must contain finite floats only." }
  }

  val vectorDimension: Int
    get() = vector.size

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is EmbeddingVectorRecord) return false
    return canonicalPath == other.canonicalPath &&
      chunkIndex == other.chunkIndex &&
      modality == other.modality &&
      modelId == other.modelId &&
      vector.contentEquals(other.vector) &&
      sourceSizeBytes == other.sourceSizeBytes &&
      sourceLastModifiedEpochMs == other.sourceLastModifiedEpochMs &&
      updatedAtEpochMs == other.updatedAtEpochMs
  }

  override fun hashCode(): Int {
    var result = canonicalPath.hashCode()
    result = 31 * result + chunkIndex
    result = 31 * result + modality.hashCode()
    result = 31 * result + modelId.hashCode()
    result = 31 * result + vector.contentHashCode()
    result = 31 * result + sourceSizeBytes.hashCode()
    result = 31 * result + sourceLastModifiedEpochMs.hashCode()
    result = 31 * result + updatedAtEpochMs.hashCode()
    return result
  }
}

/**
 * Bounded search result item produced by brute-force cosine similarity ranking (Phase S3).
 */
data class SemanticSearchHit(
  val canonicalPath: String,
  val displayName: String,
  val mimeType: String,
  val modality: EmbeddingModality,
  val bestChunkIndex: Int,
  val cosineScore: Float,
)

/**
 * Honest query response pairing bounded ranked hits with [SearchReadinessState] and
 * [EmbeddingModelReadiness] so callers never overstate search capability.
 */
data class SemanticQueryResult(
  val readiness: SearchReadinessState,
  val modelReadiness: EmbeddingModelReadiness,
  val hits: List<SemanticSearchHit>,
  val indexedFileCount: Int,
  val embeddedFileCount: Int,
)

/**
 * Encrypted local database contract for storing and atomically replacing per-file embedding BLOBs.
 */
interface EmbeddingIndexStore {
  fun observeEmbeddingCount(): Flow<Int>

  suspend fun getEmbeddingsForFile(canonicalPath: String): List<EmbeddingVectorRecord>

  suspend fun getEmbeddingsByModality(modality: EmbeddingModality): List<EmbeddingVectorRecord>

  suspend fun getAllEmbeddings(): List<EmbeddingVectorRecord>

  /**
   * Visits stored vectors for [modality] one at a time. Implementations may page through
   * storage so the whole table is never held in memory at once.
   */
  suspend fun forEachEmbeddingByModality(
    modality: EmbeddingModality,
    visit: (EmbeddingVectorRecord) -> Unit,
  ) {
    getEmbeddingsByModality(modality).forEach(visit)
  }

  suspend fun countEmbeddedFiles(): Int =
    getAllEmbeddings().asSequence().map { it.canonicalPath }.distinct().count()

  /**
   * Atomically replaces all vectors for [canonicalPath] and [modality] in a single transaction
   * (docs/SEMANTIC_SEARCH_V2_PLAN.md Section 3: "Write one transaction per file").
   */
  suspend fun replaceEmbeddingsForFile(
    canonicalPath: String,
    modality: EmbeddingModality,
    records: List<EmbeddingVectorRecord>,
  )

  suspend fun deleteByCanonicalPath(canonicalPath: String)

  suspend fun deleteAll()
}
