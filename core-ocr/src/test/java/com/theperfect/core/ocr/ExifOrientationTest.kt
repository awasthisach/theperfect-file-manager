package com.theperfect.core.ocr

import java.io.File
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
    val missingFile = File(tempFolder.root, "does-not-exist.jpg")

    assertEquals(0, readExifRotationDegrees(nonExifFile))
    assertEquals(0, readExifRotationDegrees(missingFile))
  }
}
