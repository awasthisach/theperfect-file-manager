package com.theperfect.core.search

import kotlin.math.sqrt

/**
 * Pure Kotlin vector math utilities for Phase S3 brute-force cosine similarity search.
 */
object VectorMath {

  private const val MIN_NORM_EPSILON: Double = 1e-12

  /**
   * Returns a unit-length L2-normalized copy of [vector], or null if [vector] is empty,
   * contains non-finite values (NaN/Infinity), or has near-zero norm.
   */
  fun l2Normalize(vector: FloatArray): FloatArray? {
    if (vector.isEmpty()) return null
    var sumSquares = 0.0
    for (v in vector) {
      if (!v.isFinite()) return null
      val d = v.toDouble()
      sumSquares += d * d
    }
    if (sumSquares <= MIN_NORM_EPSILON) return null
    val norm = sqrt(sumSquares)
    return FloatArray(vector.size) { i -> (vector[i].toDouble() / norm).toFloat() }
  }

  /**
   * Computes exact cosine similarity between [a] and [b], returning a value clamped to [-1f, 1f].
   * Throws [IllegalArgumentException] on mismatched or empty dimensions.
   */
  fun cosineSimilarity(
    a: FloatArray,
    b: FloatArray,
  ): Float {
    require(a.isNotEmpty() && a.size == b.size) {
      "Cosine similarity requires non-empty vectors of equal dimension (got ${a.size} and ${b.size})."
    }
    var dot = 0.0
    var normA = 0.0
    var normB = 0.0
    for (i in a.indices) {
      val av = a[i]
      val bv = b[i]
      if (!av.isFinite() || !bv.isFinite()) return 0f
      val ad = av.toDouble()
      val bd = bv.toDouble()
      dot += ad * bd
      normA += ad * ad
      normB += bd * bd
    }
    if (normA <= MIN_NORM_EPSILON || normB <= MIN_NORM_EPSILON) return 0f
    val raw = dot / (sqrt(normA) * sqrt(normB))
    return raw.coerceIn(-1.0, 1.0).toFloat()
  }
}
