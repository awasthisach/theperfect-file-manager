package com.theperfect.core.model.search

/**
 * Honest readiness states defined by docs/SEMANTIC_SEARCH_V2_PLAN.md Section 2.
 */
enum class SearchReadinessState {
  INDEXING,
  READY,
  PARTIALLY_READY,
  NOT_SUPPORTED,
}

/**
 * On-device embedding provider boundary (Phase S3; no ML model wired in Phase S1).
 */
interface EmbeddingProvider {
  val providerId: String
  val vectorDimension: Int

  suspend fun embedText(text: String): FloatArray?
}

/**
 * Reserved plugin boundary for future cloud search (S-4, Phase S6).
 * Not implemented, not wired, and disabled by default in v1.
 */
interface CloudIndexProvider {
  val providerId: String
  val enabledByDefault: Boolean
    get() = false
}
