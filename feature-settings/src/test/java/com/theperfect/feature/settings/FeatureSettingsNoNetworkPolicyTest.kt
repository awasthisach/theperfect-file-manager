package com.theperfect.feature.settings

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static compliance checks for `:feature-settings` (Item B4):
 * - Zero network API imports or references in `feature-settings/src/main`.
 * - OD-12: Zero prohibited "AI", "neural", or "semantic" wording in user-facing UI, strings, or B4 docs.
 * - OD-22: Privacy policy text, support email, and privacy URL remain explicit owner placeholders.
 */
class FeatureSettingsNoNetworkPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }

  @Test
  fun staticCheck_featureSettingsModule_containsZeroNetworkApiReferences() {
    val mainSrc = File(repoRoot(), "feature-settings/src/main")
    assertTrue("Expected feature-settings/src/main to exist", mainSrc.isDirectory)

    val forbiddenTokens = listOf(
      "java.net.",
      "javax.net.",
      "okhttp3",
      "retrofit2",
      "io.ktor",
      "HttpURLConnection",
      "android.net.ConnectivityManager",
    )

    val ktFiles = mainSrc.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    assertTrue("Expected production Kotlin files in feature-settings", ktFiles.size >= 4)

    for (file in ktFiles) {
      val content = file.readText()
      for (token in forbiddenTokens) {
        assertFalse(
          "Network token '$token' is forbidden in feature-settings file ${file.path}",
          content.contains(token),
        )
      }
    }
  }

  @Test
  fun staticCheck_featureSettingsAndB4Doc_containNoProhibitedOd12Wording_andKeepOd22Placeholders() {
    val root = repoRoot()
    val filesToInspect = listOf(
      File(root, "feature-settings/src/main/res/values/strings.xml"),
      File(root, "feature-settings/src/main/java/com/theperfect/feature/settings/SettingsScreen.kt"),
      File(root, "feature-settings/src/main/java/com/theperfect/feature/settings/PrivacyScreen.kt"),
      File(root, "docs/B4_SETTINGS_PRIVACY.md"),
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

    val stringsXml = File(root, "feature-settings/src/main/res/values/strings.xml").readText()
    assertTrue(
      "OD-22 privacy policy placeholder must remain present",
      stringsXml.contains("OWNER_TODO: OD-22"),
    )
    assertTrue(
      "OD-22 support email placeholder must remain present",
      stringsXml.contains("privacy_support_email_placeholder"),
    )
    assertTrue(
      "OD-22 privacy URL placeholder must remain present",
      stringsXml.contains("privacy_policy_url_placeholder"),
    )
  }
}
