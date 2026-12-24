package com.theperfect.core.ocr

import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ExifOrientationTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun exifOrientationToRotationDegrees_mapsStandardOrientationsAndUnknownToZero() {
    assertEquals(0, exifOrientationToRotationDegrees(1))
    assertEquals(90, exifOrientationToRotationDegrees(6))
    assertEquals(180, exifOrientationToRotationDegrees(3))
    assertEquals(270, exifOrientationToRotationDegrees(8))

    // Unknown, undefined, and mirrored/non-standard orientation values fall back to 0.
    for (unknown in listOf(-1, 0, 2, 4, 5, 7, 9, 99)) {
      assertEquals("Expected 0 degrees for EXIF orientation $unknown", 0, exifOrientationToRotationDegrees(unknown))
    }
  }

  @Test
  fun readExifRotationDegrees_nonExifAndMissingFiles_returnZeroSafely() {
    val nonExifFile = tempFolder.newFile("plain.bin").apply {
      writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03))
    }
    val malformedJpeg = tempFolder.newFile("truncated.jpg").apply {
      writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x00, 0x02))
    }
    val missingFile = File(tempFolder.root, "does-not-exist.jpg")

    assertEquals(0, readExifRotationDegrees(nonExifFile))
    assertEquals(0, readExifRotationDegrees(malformedJpeg))
    assertEquals(0, readExifRotationDegrees(missingFile))
  }

  @Test
  fun readExifRotationDegrees_readsRealJpegOrientationsAndHandlesPng() {
    val cases = listOf(
      ExifInterface.ORIENTATION_NORMAL to 0,
      ExifInterface.ORIENTATION_ROTATE_90 to 90,
      ExifInterface.ORIENTATION_ROTATE_180 to 180,
      ExifInterface.ORIENTATION_ROTATE_270 to 270,
    )
    for ((orientation, expectedDegrees) in cases) {
      val jpeg = tempFolder.newFile("exif_$expectedDegrees.jpg")
      val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
      FileOutputStream(jpeg).use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
      }
      bitmap.recycle()

      ExifInterface(jpeg.absolutePath).apply {
        setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        saveAttributes()
      }

      assertEquals(
        "Expected $expectedDegrees degrees for EXIF orientation $orientation",
        expectedDegrees,
        readExifRotationDegrees(jpeg),
      )
    }

    val png = tempFolder.newFile("plain.png")
    val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
    FileOutputStream(png).use { out ->
      bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    }
    bitmap.recycle()
    assertEquals(0, readExifRotationDegrees(png))
  }
}
