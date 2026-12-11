package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static policy test verifying release R8 shrinking and scoped ProGuard keep rules (Item A4).
 */
class ReleaseShrinkingPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile
  }

  private fun extractReleaseBuildTypeBlock(buildGradleText: String): String {
    val buildTypesIndex = buildGradleText.indexOf("buildTypes")
    assertTrue("app/build.gradle.kts must declare buildTypes", buildTypesIndex >= 0)
    val releaseIndex = buildGradleText.indexOf("release {", startIndex = buildTypesIndex)
    assertTrue("app/build.gradle.kts must declare release buildType", releaseIndex >= 0)

    var depth = 0
    var started = false
    for (i in releaseIndex until buildGradleText.length) {
      when (buildGradleText[i]) {
        '{' -> {
          depth++
          started = true
        }
        '}' -> {
          depth--
          if (started && depth == 0) {
            return buildGradleText.substring(releaseIndex, i + 1)
          }
        }
      }
    }
    throw AssertionError("Unclosed release { ... } block in app/build.gradle.kts")
  }

  @Test
  fun staticCheck_releaseBuildType_enablesMinifyAndResourceShrinking() {
    val buildGradle = File(repoRoot(), "app/build.gradle.kts")
    assertTrue("app/build.gradle.kts must exist", buildGradle.exists())

    val releaseBlock = extractReleaseBuildTypeBlock(buildGradle.readText())
    assertTrue(
      "release buildType must set isMinifyEnabled = true",
      Regex("""\bisMinifyEnabled\s*=\s*true\b""").containsMatchIn(releaseBlock),
    )
    assertTrue(
      "release buildType must set isShrinkResources = true",
      Regex("""\bisShrinkResources\s*=\s*true\b""").containsMatchIn(releaseBlock),
    )
    assertTrue(
      "release buildType must use proguard-android-optimize.txt",
      releaseBlock.contains("proguard-android-optimize.txt"),
    )
    assertTrue(
      "release buildType must reference proguard-rules.pro",
      releaseBlock.contains("proguard-rules.pro"),
    )
  }

  @Test
  fun staticCheck_proguardRules_protectsSqlCipherMlKitAndRoomWithoutBlanketKeepAll() {
    val proguardFile = File(repoRoot(), "app/proguard-rules.pro")
    assertTrue("app/proguard-rules.pro must exist", proguardFile.exists())

    val activeLines = proguardFile
      .readLines()
      .map { it.trim() }
      .filter { it.isNotEmpty() && !it.startsWith("#") }
    val activeRules = activeLines.joinToString("\n")

    assertTrue(
      "proguard-rules.pro must keep SQLCipher (net.zetetic) classes",
      activeLines.any { it.startsWith("-keep") && it.contains("net.zetetic") },
    )
    assertTrue(
      "proguard-rules.pro must keep ML Kit (com.google.mlkit) classes",
      activeLines.any { it.startsWith("-keep") && it.contains("com.google.mlkit") },
    )
    assertTrue(
      "proguard-rules.pro must keep Room classes (androidx.room.RoomDatabase)",
      activeLines.any { it.startsWith("-keep") && it.contains("androidx.room") },
    )
    assertFalse(
      "proguard-rules.pro must not use blanket -keep class ** { *; }",
      Regex("""-keep\s+class\s+\*\*\s*\{\s*\*\s*;\s*\}""").containsMatchIn(activeRules),
    )
  }
}
