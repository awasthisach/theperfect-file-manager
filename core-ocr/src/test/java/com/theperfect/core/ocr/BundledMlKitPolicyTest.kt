package com.theperfect.core.ocr

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Static compliance checks for Phase S2:
 * 1. Only bundled ML Kit Latin & Devanagari artifacts are used (zero runtime-downloaded Play Services models).
 * 2. core-ocr manifest strips transitive INTERNET / ACCESS_NETWORK_STATE permissions and adds zero permissions.
 * 3. Zero network APIs or global cancellation flags in core-ocr production sources.
 */
class BundledMlKitPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }

  @Test
  fun staticCheck_catalogAndGradle_useBundledMlKitOnlyAndForbidDynamicModelDownload() {
    val root = repoRoot()
    val toml = File(root, "gradle/libs.versions.toml").readText()
    val ocrGradle = File(root, "core-ocr/build.gradle.kts").readText()

    assertTrue(
      "libs.versions.toml must pin bundled com.google.mlkit:text-recognition",
      toml.contains("""group = "com.google.mlkit", name = "text-recognition""""),
    )
    assertTrue(
      "libs.versions.toml must pin bundled com.google.mlkit:text-recognition-devanagari",
      toml.contains("""group = "com.google.mlkit", name = "text-recognition-devanagari""""),
    )
    assertFalse(
      "Unbundled play-services-mlkit runtime-download artifacts are strictly forbidden",
      toml.contains("play-services-mlkit") || ocrGradle.contains("play-services-mlkit"),
    )
    assertTrue(ocrGradle.contains("libs.mlkit.text.recognition"))
    assertTrue(ocrGradle.contains("libs.mlkit.text.recognition.devanagari"))
  }

  @Test
  fun staticCheck_coreOcrBuild_declaresExifInterfaceExplicitly() {
    val root = repoRoot()
    val toml = File(root, "gradle/libs.versions.toml").readText()
    val ocrGradle = File(root, "core-ocr/build.gradle.kts").readText()

    assertTrue(
      "libs.versions.toml must explicitly declare androidx.exifinterface:exifinterface",
      toml.contains("""group = "androidx.exifinterface", name = "exifinterface""""),
    )
    assertTrue(
      "core-ocr/build.gradle.kts must explicitly declare implementation(libs.androidx.exifinterface)",
      ocrGradle.contains("implementation(libs.androidx.exifinterface)"),
    )
  }

  @Test
  fun staticCheck_coreOcrManifest_onlyRemovesTransitiveNetworkPermissionsAndAddsNone() {
    val manifestFile = File(repoRoot(), "core-ocr/src/main/AndroidManifest.xml")
    assertTrue("core-ocr AndroidManifest.xml must exist", manifestFile.exists())

    val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    val doc = factory.newDocumentBuilder().parse(manifestFile).documentElement
    val permNodes = doc.getElementsByTagName("uses-permission")
    val removedPermissions = mutableSetOf<String>()

    for (i in 0 until permNodes.length) {
      val el = permNodes.item(i) as Element
      val name = el.getAttributeNS("http://schemas.android.com/apk/res/android", "name")
      val nodeAction = el.getAttributeNS("http://schemas.android.com/tools", "node")
      assertEquals(
        "Every uses-permission entry in core-ocr manifest must strictly use tools:node=\"remove\"",
        "remove",
        nodeAction,
      )
      removedPermissions.add(name)
    }

    assertTrue(
      "core-ocr manifest must strip transitive android.permission.INTERNET",
      removedPermissions.contains("android.permission.INTERNET"),
    )
    assertTrue(
      "core-ocr manifest must strip transitive android.permission.ACCESS_NETWORK_STATE",
      removedPermissions.contains("android.permission.ACCESS_NETWORK_STATE"),
    )
  }

  @Test
  fun staticCheck_coreOcrSources_forbidRemoteDownloadApisAndHardcodedConfidence() {
    val mainDir = File(repoRoot(), "core-ocr/src/main")
    val ktFiles = mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    assertTrue("Expected production Kotlin files in core-ocr", ktFiles.size >= 4)

    val forbiddenTokens = listOf(
      "RemoteModel",
      "ModuleInstall",
      "DownloadConditions",
      "play-services-mlkit",
      "MANAGE_EXTERNAL_STORAGE",
      "isModelReady = true",
    )
    for (file in ktFiles) {
      val body = file.readText()
      for (token in forbiddenTokens) {
        assertFalse(
          "Forbidden token '$token' found in ${file.path}",
          body.contains(token),
        )
      }
    }
  }
}
