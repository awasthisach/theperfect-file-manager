package com.theperfect.core.search

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static enforcement required by docs/SEMANTIC_SEARCH_V2_PLAN.md Sections 4 & 8:
 * Search, storage inventory, OCR, and search-UI modules must NEVER import or invoke network APIs in v1.
 */
class SearchModuleNoNetworkPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }

  @Test
  fun staticCheck_searchAndIndexingModules_containZeroNetworkApiReferences() {
    val root = repoRoot()
    val protectedModules = listOf("core-search", "core-storage", "core-ocr", "feature-search")
    val forbiddenTokens = listOf(
      "java.net.",
      "javax.net.",
      "okhttp3",
      "retrofit2",
      "io.ktor",
      "HttpURLConnection",
      "android.net.ConnectivityManager",
    )

    var scannedCount = 0
    for (moduleName in protectedModules) {
      val mainSrc = File(root, "$moduleName/src/main")
      if (!mainSrc.exists()) continue
      val ktFiles = mainSrc.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
      for (file in ktFiles) {
        scannedCount++
        val content = file.readText()
        for (token in forbiddenTokens) {
          assertFalse(
            "Network token '$token' is forbidden in on-device search/storage module file ${file.path}",
            content.contains(token),
          )
        }
      }
    }

    assertTrue("Expected at least 2 production Kotlin files scanned in search/storage modules", scannedCount >= 2)
  }
}
