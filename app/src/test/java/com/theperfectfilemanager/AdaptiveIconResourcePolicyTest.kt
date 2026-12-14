package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveIconResourcePolicyTest {

  @Test
  fun adaptiveLauncherIcons_useUnqualifiedAnyDpiResources_whenMinSdkIs26() {
    val root = repoRoot()
    val appRes = File(root, "app/src/main/res")
    val build = File(root, "app/build.gradle.kts").readText()
    val icon = File(appRes, "mipmap-anydpi/ic_launcher.xml")
    val roundIcon = File(appRes, "mipmap-anydpi/ic_launcher_round.xml")

    assertTrue("App minSdk must remain 26 for unqualified adaptive icons", build.contains("minSdk = 26"))
    assertTrue("Launcher adaptive icon must exist in mipmap-anydpi", icon.isFile)
    assertTrue("Round launcher adaptive icon must exist in mipmap-anydpi", roundIcon.isFile)
    assertFalse("Redundant mipmap-anydpi-v26 directory must be removed", File(appRes, "mipmap-anydpi-v26").exists())
    assertTrue(icon.readText().contains("<adaptive-icon"))
    assertTrue(roundIcon.readText().contains("<adaptive-icon"))
  }

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }
}
