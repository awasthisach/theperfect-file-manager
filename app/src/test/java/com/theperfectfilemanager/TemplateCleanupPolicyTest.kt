package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static policy test ensuring leftover template theme/color names do not remain under app/src
 * (Item 18).
 */
class TemplateCleanupPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "app/src").exists()) cwd else cwd.parentFile
  }

  @Test
  fun staticCheck_appSrc_hasNoLeftoverTemplateThemeOrColorNames() {
    val appSrcDir = File(repoRoot(), "app/src")
    assertTrue("app/src directory must exist", appSrcDir.exists())

    val forbiddenTokens = listOf(
      listOf("My", "Application").joinToString(""),
      listOf("Purple", "80").joinToString(""),
    )

    val violations = mutableListOf<String>()
    appSrcDir
      .walkTopDown()
      .filter { it.isFile }
      .forEach { file ->
        val content = file.readText()
        for (token in forbiddenTokens) {
          if (content.contains(token)) {
            violations.add("${file.relativeTo(repoRoot()).path}: contains '$token'")
          }
        }
      }

    assertTrue(
      "Leftover template names found in app/src:\n${violations.joinToString("\n")}",
      violations.isEmpty(),
    )
  }
  @Test
  fun staticCheck_legacyTemplateColorsResourceIsRemoved() {
    val legacyColors = File(repoRoot(), "app/src/main/res/values/colors.xml")
    assertTrue("Unused Android template colors must not remain", !legacyColors.exists())
  }
}
