package com.theperfectfilemanager

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Static XML checks verifying Phase 0/1 manifest, resource, and backup-exclusion declarations.
 * Note: These are static XML checks, not runtime Android OS backup behaviour tests.
 */
class ManifestSecurityPolicyTest {

  private fun appFile(relativePath: String): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val direct = File(cwd, relativePath)
    if (direct.exists()) return direct
    val fromRoot = File(cwd, "app/$relativePath")
    require(fromRoot.exists()) { "Expected file not found: $relativePath (cwd=${cwd.absolutePath})" }
    return fromRoot
  }

  private fun parseXml(file: File): Element {
    val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    return factory.newDocumentBuilder().parse(file).documentElement
  }

  @Test
  fun staticCheck_manifest_disablesAndroidAutoBackup() {
    val root = parseXml(appFile("src/main/AndroidManifest.xml"))
    val appNode = root.getElementsByTagName("application").item(0) as Element
    val allowBackup = appNode.getAttributeNS("http://schemas.android.com/apk/res/android", "allowBackup")
    assertEquals("android:allowBackup must be explicitly false", "false", allowBackup)
  }

  @Test
  fun staticCheck_manifest_declaresOnlyManageExternalStoragePermission() {
    val root = parseXml(appFile("src/main/AndroidManifest.xml"))
    val permissions = root.getElementsByTagName("uses-permission")
    val declared = (0 until permissions.length).map { index ->
      val el = permissions.item(index) as Element
      el.getAttributeNS("http://schemas.android.com/apk/res/android", "name")
    }
    assertEquals(
      "Manifest must declare exactly one permission: android.permission.MANAGE_EXTERNAL_STORAGE (S-2, OD-20)",
      listOf("android.permission.MANAGE_EXTERNAL_STORAGE"),
      declared,
    )
  }

  @Test
  fun staticCheck_backupRules_excludeAllSensitiveDomains() {
    val expectedDomains = setOf("root", "file", "database", "sharedpref", "external")

    val legacyRoot = parseXml(appFile("src/main/res/xml/backup_rules.xml"))
    val legacyExcludes = (0 until legacyRoot.getElementsByTagName("exclude").length)
      .map { (legacyRoot.getElementsByTagName("exclude").item(it) as Element).getAttribute("domain") }
      .toSet()
    assertTrue("Legacy backup_rules.xml must exclude all domains", legacyExcludes.containsAll(expectedDomains))

    val modernRoot = parseXml(appFile("src/main/res/xml/data_extraction_rules.xml"))
    val cloudBackup = modernRoot.getElementsByTagName("cloud-backup").item(0) as Element
    val cloudExcludes = (0 until cloudBackup.getElementsByTagName("exclude").length)
      .map { (cloudBackup.getElementsByTagName("exclude").item(it) as Element).getAttribute("domain") }
      .toSet()
    assertTrue("cloud-backup must exclude all domains", cloudExcludes.containsAll(expectedDomains))

    val deviceTransfer = modernRoot.getElementsByTagName("device-transfer").item(0) as Element
    val transferExcludes = (0 until deviceTransfer.getElementsByTagName("exclude").length)
      .map { (deviceTransfer.getElementsByTagName("exclude").item(it) as Element).getAttribute("domain") }
      .toSet()
    assertTrue("device-transfer must exclude all domains", transferExcludes.containsAll(expectedDomains))
  }

  @Test
  fun staticCheck_stringsXml_matchesOwnerApprovedProductName() {
    val root = parseXml(appFile("src/main/res/values/strings.xml"))
    val strings = root.getElementsByTagName("string")
    var appName: String? = null
    for (i in 0 until strings.length) {
      val el = strings.item(i) as Element
      if (el.getAttribute("name") == "app_name") {
        appName = el.textContent
      }
    }
    assertEquals("The Perfect", appName)
  }

  @Test
  fun staticCheck_appBuildConfig_matchesApprovedApplicationId() {
    assertEquals("com.theperfectfilemanager", BuildConfig.APPLICATION_ID)
  }
  @Test
  fun staticCheck_mainActivityDoesNotDuplicateApplicationLabel() {
    val root = parseXml(appFile("src/main/AndroidManifest.xml"))
    val activities = root.getElementsByTagName("activity")
    assertTrue("Main activity must exist", activities.length > 0)
    val activity = activities.item(0) as Element
    assertEquals("Activity should inherit the application label", "", activity.getAttributeNS(
      "http://schemas.android.com/apk/res/android", "label"
    ))
  }
}
