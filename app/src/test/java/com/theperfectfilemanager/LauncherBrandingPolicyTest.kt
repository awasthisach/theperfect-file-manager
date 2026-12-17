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
  fun launcher_usesAdaptiveGlobeIconWithoutDensityFallbacks() {
    val root = repoRoot()
    val res = File(root, "app/src/main/res")
    val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
    val adaptive = File(res, "mipmap-anydpi/ic_launcher.xml").readText()
    val adaptiveRound = File(res, "mipmap-anydpi/ic_launcher_round.xml").readText()
    val foreground = File(res, "drawable/ic_launcher_foreground.xml").readText()
    val background = File(res, "drawable/ic_launcher_background.xml").readText()
    val monochrome = File(res, "drawable/ic_launcher_monochrome.xml").readText()

    assertTrue(manifest.contains("""android:icon="@mipmap/ic_launcher""""))
    assertTrue(manifest.contains("""android:roundIcon="@mipmap/ic_launcher_round""""))
    assertTrue(adaptive.contains("""<monochrome android:drawable="@drawable/ic_launcher_monochrome"""" ))
    assertTrue(adaptiveRound.contains("""<monochrome android:drawable="@drawable/ic_launcher_monochrome"""" ))
    assertTrue(foreground.contains("@drawable/ic_launcher_globe_foreground"))
    assertTrue(monochrome.contains("@drawable/ic_launcher_globe_monochrome"))
    assertTrue(background.contains("#FFFFFF"))
    assertTrue(
      "Globe foreground PNG must exist",
      File(res, "drawable-xxxhdpi/ic_launcher_globe_foreground.png").exists(),
    )
    assertTrue(
      "Globe monochrome PNG must exist",
      File(res, "drawable-xxxhdpi/ic_launcher_globe_monochrome.png").exists(),
    )

    val oldDensityFallbacks = listOf("hdpi", "mdpi", "xhdpi", "xxhdpi", "xxxhdpi")
      .flatMap { density ->
        listOf("ic_launcher.webp", "ic_launcher_round.webp").map { name ->
          File(res, "mipmap-$density/$name")
        }
      }
    assertTrue(
      "Old generated density-specific launcher bitmaps must not remain",
      oldDensityFallbacks.none { it.exists() },
    )
  }
}
