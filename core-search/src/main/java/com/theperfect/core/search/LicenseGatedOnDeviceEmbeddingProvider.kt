package com.theperfect.core.search

import com.theperfect.core.model.search.EmbeddingModelReadiness
import com.theperfect.core.model.search.ImageEmbeddingProvider
import com.theperfect.core.model.search.TextEmbeddingProvider

/**
 * Honest default on-device text embedding provider used before human S-3 model license sign-off
 * or when no verified local model asset is installed.
 *
 * Strictly obeys the Do-Not-Carry list:
 * - Never fakes neural semantic embeddings with hashes, n-grams, or heuristics.
 * - Never downloads model weights over the network.
 */
class LicenseGatedTextEmbeddingProvider(
  override val readiness: EmbeddingModelReadiness = EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP,
  override val providerId: String = "on_device_text_unconfigured",
  override val modelId: String = "unverified_s3_pending",
  override val vectorDimension: Int = 0,
) : TextEmbeddingProvider {
  init {
    require(readiness != EmbeddingModelReadiness.READY) {
      "LicenseGatedTextEmbeddingProvider cannot report READY without a verified on-device model."
    }
  }

  override suspend fun embedText(text: String): FloatArray? = null
}

/**
 * Honest default on-device image embedding provider used before human S-3 model license sign-off
 * or when no verified local model asset is installed.
 */
class LicenseGatedImageEmbeddingProvider(
  override val readiness: EmbeddingModelReadiness = EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP,
  override val providerId: String = "on_device_image_unconfigured",
  override val modelId: String = "unverified_s3_pending",
  override val vectorDimension: Int = 0,
) : ImageEmbeddingProvider {
  init {
    require(readiness != EmbeddingModelReadiness.READY) {
      "LicenseGatedImageEmbeddingProvider cannot report READY without a verified on-device model."
    }
  }

  override suspend fun embedImageBytes(
    imageBytes: ByteArray,
    mimeType: String,
  ): FloatArray? = null

  override suspend fun embedImageQueryText(query: String): FloatArray? = null
}
