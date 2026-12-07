package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherBrandingPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "app/src").exists()) cwd else cwd.parentFile
  }

  @Test
  fun launcher_usesAdaptiveMonochromeAndVectorLegacyIconsWithoutTemplateBitmaps() {
    val root = repoRoot()
    val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
    val adaptive = File(root, "app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml").readText()
    val adaptiveRound = File(root, "app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml").readText()
    val foreground = File(root, "app/src/main/res/drawable/ic_launcher_foreground.xml").readText()
    val background = File(root, "app/src/main/res/drawable/ic_launcher_background.xml").readText()
    val monochrome = File(root, "app/src/main/res/drawable/ic_launcher_monochrome.xml").readText()
    val legacy = File(root, "app/src/main/res/drawable/ic_launcher_legacy.xml").readText()
    val legacyFallback = File(root, "app/src/main/res/mipmap-anydpi/ic_launcher.xml").readText()
    val legacyRoundFallback = File(root, "app/src/main/res/mipmap-anydpi/ic_launcher_round.xml").readText()

    assertTrue(manifest.contains("""android:icon="@mipmap/ic_launcher""""))
    assertTrue(manifest.contains("""android:roundIcon="@mipmap/ic_launcher_round""""))
    assertTrue(adaptive.contains("""<monochrome android:drawable="@drawable/ic_launcher_monochrome"""" ))
    assertTrue(adaptiveRound.contains("""<monochrome android:drawable="@drawable/ic_launcher_monochrome"""" ))
    assertTrue(foreground.contains("""android:viewportWidth="108""""))
    assertTrue(foreground.contains("#E8B65A"))
    assertTrue(background.contains("#102B3F"))
    assertTrue(monochrome.contains("#FFFFFFFF"))
    assertTrue(legacy.contains("#E8B65A"))
    assertTrue(legacyFallback.contains("@drawable/ic_launcher_legacy"))
    assertTrue(legacyRoundFallback.contains("@drawable/ic_launcher_legacy"))

    val oldDensityFallbacks = listOf("hdpi", "mdpi", "xhdpi", "xxhdpi", "xxxhdpi")
      .flatMap { density ->
        listOf("ic_launcher.webp", "ic_launcher_round.webp").map { name ->
          File(root, "app/src/main/res/mipmap-$density/$name")
        }
      }
    assertTrue(
      "Old generated density-specific launcher bitmaps must not remain",
      oldDensityFallbacks.none { it.exists() },
    )
  }
}
