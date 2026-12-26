package com.theperfect.core.ocr

import android.graphics.Bitmap
import com.theperfect.core.model.search.OcrScript
import java.io.Closeable
import java.io.File

import java.util.concurrent.atomic.AtomicInteger

/**
 * Thread-safe ref-count guard ensuring an Android Bitmap is recycled only after both the page
 * decoder and any in-flight async ML Kit recognition task finish referencing it (H1).
 */
internal class PageLease(private val onFinalRelease: () -> Unit) {
  private val refCount = AtomicInteger(1)

  fun retain(): Boolean {
    while (true) {
      val current = refCount.get()
      if (current <= 0) return false
      if (refCount.compareAndSet(current, current + 1)) return true
    }
  }

  fun release() {
    if (refCount.decrementAndGet() == 0) {
      onFinalRelease()
    }
  }
}

/**
 * Abstraction over a decoded raster page passed to an on-device [ScriptTextRecognizer].
 * Android runtime uses [BitmapPageHandle]; JVM unit/fixture tests may use [FixturePageHandle]
 * without invoking unimplemented android.graphics.Bitmap stubs.
 */
sealed interface OcrPageHandle {
  class BitmapPageHandle(
    val bitmap: Bitmap,
    val rotationDegrees: Int = 0,
  ) : OcrPageHandle {
    private val lease = PageLease {
      if (!bitmap.isRecycled) {
        bitmap.recycle()
      }
    }

    internal fun retain(): Boolean = lease.retain()

    internal fun release() {
      lease.release()
    }

    override fun equals(other: Any?): Boolean {
      if (this === other) return true
      if (other !is BitmapPageHandle) return false
      return bitmap == other.bitmap && rotationDegrees == other.rotationDegrees
    }

    override fun hashCode(): Int = 31 * bitmap.hashCode() + rotationDegrees

    override fun toString(): String =
      "BitmapPageHandle(rotationDegrees=$rotationDegrees)"
  }

  data class FixturePageHandle(
    val fixturePath: String,
    val pageIndex: Int,
    val width: Int,
    val height: Int,
  ) : OcrPageHandle
}

/**
 * On-device text recognizer contract for a single bundled script model (Latin or Devanagari).
 */
interface ScriptTextRecognizer : Closeable {
  val script: OcrScript
  val isBundledOnDevice: Boolean

  suspend fun recognize(page: OcrPageHandle): String
}

/**
 * Decodes supported raster images (JPEG, PNG, WebP) and scanned PDF pages into bitmaps
 * for strictly on-device OCR processing.
 */
interface OcrPageDecoder {
  suspend fun decodePages(
    file: File,
    mimeType: String,
    maxPdfPages: Int,
    onPage: suspend (pageIndex: Int, totalPages: Int, page: OcrPageHandle) -> Unit,
  ): Int
}

/**
 * Safe machine-readable OCR error codes.
 * Must NEVER include raw file paths, file names, or extracted user text.
 */
object OcrErrorCodes {
  const val VAULT_PATH_FORBIDDEN: String = "VAULT_PATH_FORBIDDEN"
  const val EXCEEDS_SIZE_LIMIT: String = "EXCEEDS_SIZE_LIMIT"
  const val UNSUPPORTED_MEDIA_TYPE: String = "UNSUPPORTED_MEDIA_TYPE"
  const val FILE_NOT_FOUND: String = "FILE_NOT_FOUND"
  const val DECODE_FAILED: String = "DECODE_FAILED"
  const val PDF_RENDER_FAILED: String = "PDF_RENDER_FAILED"
  const val OCR_ENGINE_FAILED: String = "OCR_ENGINE_FAILED"
}

class OcrDecodeException(
  val errorCode: String,
  message: String,
  cause: Throwable? = null,
) : Exception(message, cause)

data class MergedOcrPageText(
  val text: String,
  val detectedScripts: Set<OcrScript>,
)

/**
 * Combines outputs from the bundled Latin and Devanagari ML Kit recognizers without
 * duplicating overlapping lines or inventing fake confidence values.
 */
object OcrScriptMerger {
  private val DEVANAGARI_RANGE = '\u0900'..'\u097F'

  fun containsDevanagari(text: String): Boolean = text.any { it in DEVANAGARI_RANGE }

  fun containsLatin(text: String): Boolean = text.any { (it in 'A'..'Z') || (it in 'a'..'z') }

  fun merge(
    latinRaw: String,
    devanagariRaw: String,
  ): MergedOcrPageText {
    val latinClean = latinRaw.trim()
    val devanagariClean = devanagariRaw.trim()

    val hasDevanagari = containsDevanagari(devanagariClean)
    val scripts = linkedSetOf<OcrScript>()

    val combinedText = when {
      hasDevanagari -> {
        scripts.add(OcrScript.DEVANAGARI)
        val devanagariLines = devanagariClean
          .lineSequence()
          .map { it.trim() }
          .filter { it.isNotEmpty() }
          .toList()
        val normalizedExisting = devanagariLines.map { normalizeForDedup(it) }.toMutableSet()
        val extraLatinLines = latinClean
          .lineSequence()
          .map { it.trim() }
          .filter { line ->
            line.isNotEmpty() &&
              containsLatin(line) &&
              normalizedExisting.add(normalizeForDedup(line))
          }
          .toList()
        val merged = (devanagariLines + extraLatinLines).joinToString("\n")
        if (containsLatin(merged)) {
          scripts.add(OcrScript.LATIN)
        }
        merged
      }
      latinClean.isNotEmpty() -> {
        if (containsLatin(latinClean)) {
          scripts.add(OcrScript.LATIN)
        }
        latinClean
      }
      devanagariClean.isNotEmpty() -> {
        if (containsLatin(devanagariClean)) {
          scripts.add(OcrScript.LATIN)
        }
        devanagariClean
      }
      else -> ""
    }

    return MergedOcrPageText(
      text = combinedText,
      detectedScripts = scripts,
    )
  }

  private fun normalizeForDedup(line: String): String =
    line.lowercase().replace(Regex("\\s+"), " ").trim()
}
