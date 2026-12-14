package com.theperfect.core.ocr

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidOcrPageDecoderKtxPolicyTest {

  @Test
  fun pdfBitmapAllocation_usesAndroidXCoreKtxFactory() {
    val root = repoRoot()
    val source = File(
      root,
      "core-ocr/src/main/java/com/theperfect/core/ocr/AndroidOcrPageDecoder.kt",
    ).readText()
    val gradle = File(root, "core-ocr/build.gradle.kts").readText()

    assertTrue(
      "AndroidX Core KTX must be an explicit core-ocr dependency",
      gradle.contains("implementation(libs.androidx.core.ktx)"),
    )
    assertTrue(
      "PDF decoder must import androidx.core.graphics.createBitmap",
      source.contains("import androidx.core.graphics.createBitmap"),
    )
    assertTrue(
      "PDF decoder must allocate the bitmap with the KTX createBitmap extension",
      source.contains("createBitmap(width, height, Bitmap.Config.ARGB_8888)"),
    )
    assertFalse(
      "PDF decoder must not call the platform Bitmap.createBitmap factory directly",
      source.contains("Bitmap.createBitmap("),
    )
  }

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }
}
