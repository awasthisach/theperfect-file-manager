package com.theperfect.core.ocr

import androidx.exifinterface.media.ExifInterface
import java.io.File

/**
 * Pure mapping from standard EXIF orientation tag values (TIFF tag 274) to clockwise
 * rotation degrees expected by ML Kit `InputImage.fromBitmap(bitmap, rotationDegrees)`.
 */
internal fun exifOrientationToRotationDegrees(orientation: Int): Int = when (orientation) {
  ExifInterface.ORIENTATION_NORMAL -> 0
  ExifInterface.ORIENTATION_ROTATE_90 -> 90
  ExifInterface.ORIENTATION_ROTATE_180 -> 180
  ExifInterface.ORIENTATION_ROTATE_270 -> 270
  else -> 0
}

/**
 * Reads the EXIF orientation of [file] using `androidx.exifinterface.media.ExifInterface`
 * (already on the classpath via bundled ML Kit) and returns clockwise rotation degrees
 * in `{0, 90, 180, 270}`. Returns `0` when no EXIF orientation is present or on read error.
 */
internal fun readExifRotationDegrees(file: File): Int = try {
  file.inputStream().use { input ->
    val orientation = ExifInterface(input).getAttributeInt(
      ExifInterface.TAG_ORIENTATION,
      ExifInterface.ORIENTATION_NORMAL,
    )
    exifOrientationToRotationDegrees(orientation)
  }
} catch (_: Exception) {
  0
}
