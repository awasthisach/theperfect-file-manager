package com.theperfect.feature.browser

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static compliance tests for Item B3 (`:feature-browser` + `core-storage` browser helpers):
 * - Zero network API imports or calls.
 * - OD-12: Zero prohibited "AI", "neural", or "semantic" wording in UI, strings, or B3 docs.
 */
class FeatureBrowserPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }

  @Test
  fun staticCheck_featureBrowserAndStorageBrowser_containZeroNetworkApiReferences() {
    val root = repoRoot()
    val dirs = listOf(
      File(root, "feature-browser/src/main"),
      File(root, "core-storage/src/main/java/com/theperfect/core/storage/browser"),
    )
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
    for (dir in dirs) {
      assertTrue("Expected directory ${dir.path} to exist", dir.isDirectory)
      val ktFiles = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
      for (file in ktFiles) {
        scannedCount++
        val content = file.readText()
        for (token in forbiddenTokens) {
          assertFalse(
            "Network token '$token' is forbidden in ${file.path}",
            content.contains(token),
          )
        }
      }
    }
    assertTrue("Expected at least 6 Kotlin files scanned across browser modules", scannedCount >= 6)
  }

  @Test
  fun staticCheck_featureBrowserAndB3Doc_containNoProhibitedOd12Wording() {
    val root = repoRoot()
    val filesToInspect = listOf(
      File(root, "feature-browser/src/main/res/values/strings.xml"),
      File(root, "feature-browser/src/main/java/com/theperfect/feature/browser/BrowserScreen.kt"),
      File(root, "feature-browser/src/main/java/com/theperfect/feature/browser/BrowserUiViewModel.kt"),
      File(root, "docs/B3_FILE_BROWSER.md"),
    )
    val forbiddenPatterns = listOf(
      Regex("\\bAI\\b", RegexOption.IGNORE_CASE),
      Regex("neural", RegexOption.IGNORE_CASE),
      Regex("semantic", RegexOption.IGNORE_CASE),
    )

    for (file in filesToInspect) {
      assertTrue("Expected ${file.path} to exist", file.isFile)
      val content = file.readText()
      for (pattern in forbiddenPatterns) {
        assertFalse(
          "OD-12 violation: prohibited pattern '${pattern.pattern}' found in ${file.path}",
          pattern.containsMatchIn(content),
        )
      }
    }
  }
}
