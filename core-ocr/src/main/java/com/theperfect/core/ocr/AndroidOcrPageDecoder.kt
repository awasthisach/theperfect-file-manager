package com.theperfect.core.ocr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Android on-device decoder for supported images (JPEG, PNG, WebP) and scanned PDFs.
 * Downsamples large images and renders PDF pages onto bounded white-background bitmaps,
 * recycling every bitmap immediately after OCR finishes on that page.
 */
class AndroidOcrPageDecoder(
  private val maxImageDimensionPx: Int = DEFAULT_MAX_IMAGE_DIMENSION_PX,
  private val maxPdfRenderDimensionPx: Int = DEFAULT_MAX_PDF_DIMENSION_PX,
) : OcrPageDecoder {

  init {
    require(maxImageDimensionPx > 0) { "maxImageDimensionPx must be positive." }
    require(maxPdfRenderDimensionPx > 0) { "maxPdfRenderDimensionPx must be positive." }
  }

  override suspend fun decodePages(
    file: File,
    mimeType: String,
    maxPdfPages: Int,
    onPage: suspend (pageIndex: Int, totalPages: Int, page: OcrPageHandle) -> Unit,
  ): Int {
    currentCoroutineContext().ensureActive()
    return when (mimeType.lowercase()) {
      "image/jpeg", "image/png", "image/webp" -> decodeRasterImage(file, onPage)
      "application/pdf" -> decodePdfPages(file, maxPdfPages, onPage)
      else -> throw OcrDecodeException(
        errorCode = OcrErrorCodes.UNSUPPORTED_MEDIA_TYPE,
        message = "Unsupported OCR media type.",
      )
    }
  }

  private suspend fun decodeRasterImage(
    file: File,
    onPage: suspend (pageIndex: Int, totalPages: Int, page: OcrPageHandle) -> Unit,
  ): Int {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
      throw OcrDecodeException(
        errorCode = OcrErrorCodes.DECODE_FAILED,
        message = "Image dimensions could not be decoded.",
      )
    }

    val decodeOptions = BitmapFactory.Options().apply {
      inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxImageDimensionPx)
      inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bitmap = BitmapFactory.decodeFile(file.absolutePath, decodeOptions)
      ?: throw OcrDecodeException(
        errorCode = OcrErrorCodes.DECODE_FAILED,
        message = "Image bitmap decode returned null.",
      )

    try {
      onPage(0, 1, OcrPageHandle.BitmapPageHandle(bitmap))
    } finally {
      if (!bitmap.isRecycled) {
        bitmap.recycle()
      }
    }
    return 1
  }

  private suspend fun decodePdfPages(
    file: File,
    maxPdfPages: Int,
    onPage: suspend (pageIndex: Int, totalPages: Int, page: OcrPageHandle) -> Unit,
  ): Int {
    require(maxPdfPages > 0) { "maxPdfPages must be positive." }
    val pfd = try {
      ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    } catch (e: Exception) {
      throw OcrDecodeException(
        errorCode = OcrErrorCodes.PDF_RENDER_FAILED,
        message = "Unable to open PDF descriptor.",
        cause = e,
      )
    }

    pfd.use { descriptor ->
      val renderer = try {
        PdfRenderer(descriptor)
      } catch (e: Exception) {
        throw OcrDecodeException(
          errorCode = OcrErrorCodes.PDF_RENDER_FAILED,
          message = "Unable to initialize PdfRenderer.",
          cause = e,
        )
      }

      renderer.use { pdf ->
        val totalPages = pdf.pageCount
        val limit = minOf(totalPages, maxPdfPages)
        for (pageIndex in 0 until limit) {
          currentCoroutineContext().ensureActive()
          val bitmap = pdf.openPage(pageIndex).use { page ->
            val (width, height) = computePdfTargetDimensions(
              pageWidth = page.width,
              pageHeight = page.height,
              maxDimensionPx = maxPdfRenderDimensionPx,
            )
            val rendered = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(rendered).drawColor(Color.WHITE)
            page.render(rendered, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            rendered
          }
          try {
            onPage(pageIndex, totalPages, OcrPageHandle.BitmapPageHandle(bitmap))
          } finally {
            if (!bitmap.isRecycled) {
              bitmap.recycle()
            }
          }
        }
        return totalPages
      }
    }
  }

  companion object {
    const val DEFAULT_MAX_IMAGE_DIMENSION_PX: Int = 2048
    const val DEFAULT_MAX_PDF_DIMENSION_PX: Int = 1600

    internal fun computeSampleSize(
      width: Int,
      height: Int,
      maxDimensionPx: Int,
    ): Int {
      var sample = 1
      val largest = max(width, height)
      while (largest / (sample * 2) >= maxDimensionPx) {
        sample *= 2
      }
      return sample
    }

    internal fun computePdfTargetDimensions(
      pageWidth: Int,
      pageHeight: Int,
      maxDimensionPx: Int,
    ): Pair<Int, Int> {
      val safeW = max(1, pageWidth)
      val safeH = max(1, pageHeight)
      val largest = max(safeW, safeH)
      val scale = maxDimensionPx.toFloat() / largest.toFloat()
      val clampedScale = scale.coerceIn(0.25f, 2.0f)
      val targetW = max(1, (safeW * clampedScale).roundToInt())
      val targetH = max(1, (safeH * clampedScale).roundToInt())
      return targetW to targetH
    }
  }
}
