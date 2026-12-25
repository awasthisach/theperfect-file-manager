package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static governance checks enforcing version catalog, minSdk 26, and OD-03 package rules:
 * - No dynamic versions, no Hilt, zero unused catalog aliases
 * - Approved :app namespace & applicationId == "com.theperfectfilemanager"
 * - Zero legacy or template package prefixes in Kotlin sources or Gradle scripts
 */
class VersionCatalogPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "gradle/libs.versions.toml").exists()) cwd else cwd.parentFile
  }

  @Test
  fun staticCheck_versionCatalog_hasNoDynamicVersionsAndNoHilt() {
    val toml = File(repoRoot(), "gradle/libs.versions.toml").readText()
    val dynamicPattern = Regex("""["'](\+|.*\.\+|latest\.release|latest\.integration|[\[\(].*[\]\)])["']""")
    assertFalse("Dynamic versions are forbidden in libs.versions.toml", dynamicPattern.containsMatchIn(toml))
    assertFalse("Hilt is forbidden by ADR-0001 (manual DI only)", toml.contains("hilt", ignoreCase = true))
  }

  @Test
  fun staticCheck_exifinterfaceUsesAtLeastStable142() {
    val toml = File(repoRoot(), "gradle/libs.versions.toml").readText()
    val version = Regex("""androidxExifinterface\s*=\s*"([0-9]+)\.([0-9]+)\.([0-9]+)""")
      .find(toml)
      ?: error("androidxExifinterface must be a stable numeric version")

    val actual = version.groupValues.drop(1).map(String::toInt)
    val minimum = listOf(1, 4, 2)
    val comparison = actual.zip(minimum).firstOrNull { (a, b) -> a != b }
    assertTrue(
      "ExifInterface must be at least stable 1.4.2; found ${actual.joinToString(".")}",
      comparison?.let { it.first > it.second } ?: actual == minimum,
    )
  }

  @Test
  fun staticCheck_versionCatalog_hasZeroUnusedAliases() {
    val root = repoRoot()
    val tomlLines = File(root, "gradle/libs.versions.toml").readLines()
    val versions = mutableListOf<String>()
    val libraries = mutableListOf<String>()
    val plugins = mutableListOf<String>()
    var section = ""

    for (raw in tomlLines) {
      val line = raw.trim()
      if (line.isEmpty() || line.startsWith("#")) continue
      when (line) {
        "[versions]" -> section = "versions"
        "[libraries]" -> section = "libraries"
        "[plugins]" -> section = "plugins"
        else -> {
          val key = line.substringBefore("=").trim()
          when (section) {
            "versions" -> versions.add(key)
            "libraries" -> libraries.add(key)
            "plugins" -> plugins.add(key)
          }
        }
      }
    }

    val tomlBody = tomlLines.joinToString("\n")
    for (v in versions) {
      assertTrue(
        "Unused version key in libs.versions.toml: $v",
        tomlBody.contains("""version.ref = "$v""""),
      )
    }

    val gradleScripts = root
      .walkTopDown()
      .filter { it.isFile && it.name == "build.gradle.kts" }
      .joinToString("\n") { it.readText() }

    for (lib in libraries) {
      val accessor = "libs." + lib.replace("-", ".")
      assertTrue(
        "Unused library alias in libs.versions.toml: $lib ($accessor)",
        gradleScripts.contains(accessor),
      )
    }

    for (plugin in plugins) {
      val accessor = "libs.plugins." + plugin.replace("-", ".")
      assertTrue(
        "Unused plugin alias in libs.versions.toml: $plugin ($accessor)",
        gradleScripts.contains(accessor),
      )
    }
  }

  @Test
  fun staticCheck_buildScriptsAndSources_enforceMinSdk26ApprovedPackageAndNoOldPackages() {
    val root = repoRoot()
    val appBuild = File(root, "app/build.gradle.kts").readText()
    assertTrue(
      ":app namespace must be com.theperfectfilemanager per OD-03",
      appBuild.contains("""namespace = "com.theperfectfilemanager""""),
    )
    assertTrue(
      "applicationId must be com.theperfectfilemanager per OD-03",
      appBuild.contains("""applicationId = "com.theperfectfilemanager""""),
    )

    val forbiddenPrefixes = listOf(
      listOf("com", "vvf").joinToString("."),
      listOf("com", "trims").joinToString("."),
      listOf("com", "example").joinToString("."),
    )

    val moduleBuilds = root
      .walkTopDown()
      .filter { it.isFile && it.name == "build.gradle.kts" && it.parentFile != root }
      .toList()

    assertTrue("Expected 14 module build files", moduleBuilds.size == 14)
    for (buildFile in moduleBuilds) {
      val text = buildFile.readText()
      assertTrue(
        "${buildFile.path} must declare minSdk = 26 per OD-16",
        text.contains("minSdk = 26"),
      )
      for (prefix in forbiddenPrefixes) {
        assertFalse(
          "${buildFile.path} must never reference forbidden package prefix $prefix",
          text.contains(prefix, ignoreCase = true),
        )
      }
    }

    val kotlinSources = root
      .walkTopDown()
      .filter {
        it.isFile &&
          it.extension == "kt" &&
          !it.path.contains("/build/") &&
          !it.path.contains("/.gradle/")
      }
      .toList()

    for (src in kotlinSources) {
      val text = src.readText()
      for (prefix in forbiddenPrefixes) {
        assertFalse(
          "${src.path} must never reference forbidden package prefix $prefix",
          text.contains(prefix, ignoreCase = true),
        )
      }
    }
  }

  @Test
  fun staticCheck_ciWorkflow_usesSetupJavaV6AndNotV4() {
    val ciWorkflow = File(repoRoot(), ".github/workflows/ci.yml")
    assertTrue(".github/workflows/ci.yml must exist", ciWorkflow.exists())
    val yaml = ciWorkflow.readText()
    assertTrue(
      ".github/workflows/ci.yml must pin actions/setup-java to a v6 commit SHA",
      Regex("""uses: actions/setup-java@[0-9a-f]{40} # v6""").containsMatchIn(yaml),
    )
    assertFalse(
      ".github/workflows/ci.yml must not use deprecated actions/setup-java@v4",
      yaml.contains("actions/setup-java@v4"),
    )
  }

  @Test
  fun staticCheck_ciWorkflow_runsAssembleReleaseAndUploadsOnlyDebugApk() {
    val ciWorkflow = File(repoRoot(), ".github/workflows/ci.yml")
    assertTrue(".github/workflows/ci.yml must exist", ciWorkflow.exists())
    val yaml = ciWorkflow.readText()
    assertTrue(
      ".github/workflows/ci.yml must run assembleRelease",
      yaml.contains("assembleRelease"),
    )
    // Parse every step list item under `steps:` (including unnamed `- uses:` steps) so no extra
    // upload-artifact step can merge into the debug APK upload block.
    val stepIndentMatch = Regex("""(?m)^([ ]*)-\s+""").find(
      yaml.substringAfter("steps:\n", missingDelimiterValue = ""),
    )
    assertTrue(
      ".github/workflows/ci.yml must define a steps list",
      stepIndentMatch != null,
    )
    val allSteps = yaml
      .split(Regex("""(?m)^[ ]{${stepIndentMatch!!.groupValues[1].length}}-\s+"""))
      .drop(1)
    val uploadSteps = allSteps.filter { it.contains("actions/upload-artifact") }
    assertTrue(
      ".github/workflows/ci.yml must contain at least one actions/upload-artifact step",
      uploadSteps.isNotEmpty(),
    )
    val releaseUpload = uploadSteps.any { it.contains("apk/release", ignoreCase = true) }
    assertFalse(
      ".github/workflows/ci.yml must never upload the release APK",
      releaseUpload,
    )
    val apkUploadSteps = uploadSteps.filter { it.contains(".apk", ignoreCase = true) }
    val debugApkPathPattern = Regex("""(?m)^\s*path:\s*app/build/outputs/apk/debug/\*\.apk\s*$""")
    assertTrue(
      ".github/workflows/ci.yml may upload only the debug APK, with exact path and 7-day retention",
      apkUploadSteps.all { step ->
        debugApkPathPattern.containsMatchIn(step) &&
          !Regex("""(?m)^\s*-\s+.*\.apk""", RegexOption.IGNORE_CASE).containsMatchIn(step) &&
          Regex("""(?m)^\s*retention-days:\s*7\s*$""").containsMatchIn(step)
      },
    )
    val debugApkUpload = apkUploadSteps.any { debugApkPathPattern.containsMatchIn(it) }
    assertTrue(
      ".github/workflows/ci.yml must upload only the debug APK artifact",
      debugApkUpload,
    )
  }
}
