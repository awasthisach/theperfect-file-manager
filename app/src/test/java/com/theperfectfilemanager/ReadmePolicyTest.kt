package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static policy test asserting that repo root README.md exists and documents
 * Overview, Build, Tests, Status, and the pending license placeholder (Item 19).
 */
class ReadmePolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }

  @Test
  fun staticCheck_repoRootReadme_existsWithRequiredHeadings() {
    val readme = File(repoRoot(), "README.md")
    assertTrue("Repo root README.md must exist", readme.exists())

    val content = readme.readText()
    val requiredHeadings = listOf(
      "## Overview",
      "## Build",
      "## Tests",
      "## Status",
    )
    for (heading in requiredHeadings) {
      assertTrue(
        "README.md must contain heading '$heading'",
        content.lines().any { it.trim() == heading },
      )
    }
    assertTrue(
      "README.md must keep license as owner-pending TBD",
      content.contains("License: TBD (owner decision pending)"),
    )
  }
}
