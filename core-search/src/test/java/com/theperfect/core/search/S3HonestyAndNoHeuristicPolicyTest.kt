package com.theperfect.core.search

import com.theperfect.core.model.search.CloudIndexProvider
import com.theperfect.core.model.search.EmbeddingModelReadiness
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static & contract enforcement for Phase S3 honesty rules:
 * 1. No unapproved ML model binaries (.tflite, .onnx, .task, .ort, .gguf) bundled before S-3 sign-off.
 * 2. Default license-gated providers never fake readiness or emit hash/heuristic vectors.
 * 3. CloudIndexProvider remains disabled by default (S-4).
 */
class S3HonestyAndNoHeuristicPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }

  @Test
  fun defaultLicenseGatedProviders_returnNullAndRejectReadyState() = runTest {
    val text = LicenseGatedTextEmbeddingProvider()
    val image = LicenseGatedImageEmbeddingProvider()

    assertEquals(EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP, text.readiness)
    assertEquals(EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP, image.readiness)
    assertNull(text.embedText("tax receipt"))
    assertNull(image.embedImageBytes(byteArrayOf(1, 2, 3), "image/png"))
    assertNull(image.embedImageQueryText("sunset"))

    var textRejectedReady = false
    try {
      LicenseGatedTextEmbeddingProvider(readiness = EmbeddingModelReadiness.READY)
    } catch (_: IllegalArgumentException) {
      textRejectedReady = true
    }
    assertTrue("LicenseGatedTextEmbeddingProvider must reject READY", textRejectedReady)
  }

  @Test
  fun cloudIndexProvider_remainsDisabledByDefault() {
    val stub = object : CloudIndexProvider {
      override val providerId: String = "reserved_cloud_spi"
    }
    assertFalse("CloudIndexProvider must remain disabled by default in v1", stub.enabledByDefault)
  }

  @Test
  fun noUnapprovedModelBinariesBundledInMainAssetsBeforeS3LegalSignOff() {
    val root = repoRoot()
    val forbiddenModelExtensions = setOf("tflite", "onnx", "task", "ort", "gguf", "bin")
    val found = mutableListOf<String>()

    root.walkTopDown()
      .onEnter { dir -> dir.name !in setOf("build", ".gradle", ".git", "test", "androidTest") }
      .filter { it.isFile }
      .forEach { file ->
        val normalized = file.invariantSeparatorsPath
        val inMainResources = normalized.contains("/src/main/assets/") || normalized.contains("/src/main/res/raw/")
        if (inMainResources && file.extension.lowercase() in forbiddenModelExtensions) {
          found.add(normalized)
        }
      }

    assertTrue(
      "Unapproved ML model binaries found before S-3 human license sign-off: $found",
      found.isEmpty(),
    )
  }
}
