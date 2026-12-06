package com.theperfect.core.ocr

import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfRenderScaleTest {

  @Test
  fun veryLargePdfPage_doesNotRaiseScaleAboveMaxDimension() {
    val (width, height) = AndroidOcrPageDecoder.computePdfTargetDimensions(
      pageWidth = 20_000,
      pageHeight = 12_000,
      maxDimensionPx = 2_000,
    )

    val scale = AndroidOcrPageDecoder.computePdfRenderScale(20_000, 12_000, 2_000)
    assertEquals(0.1f, scale, 1e-6f)
    assertTrue("Rendered largest side must be <= 2000 px, was ${max(width, height)}", max(width, height) <= 2_000)
    assertEquals(2_000, width)
    assertEquals(1_200, height)
  }

  @Test
  fun smallPdfPage_isNotScaledAboveTwoX() {
    val scale = AndroidOcrPageDecoder.computePdfRenderScale(
      pageWidth = 200,
      pageHeight = 300,
      maxDimensionPx = 2_000,
    )
    val (width, height) = AndroidOcrPageDecoder.computePdfTargetDimensions(
      pageWidth = 200,
      pageHeight = 300,
      maxDimensionPx = 2_000,
    )

    assertEquals(2.0f, scale, 1e-6f)
    assertEquals(400, width)
    assertEquals(600, height)
  }

  @Test
  fun extremeAspectRatioLargePage_clampsMinimumDimensionToAtLeastOnePixel() {
    val (width, height) = AndroidOcrPageDecoder.computePdfTargetDimensions(
      pageWidth = 20_000,
      pageHeight = 2,
      maxDimensionPx = 2_000,
    )

    assertEquals(2_000, width)
    assertTrue("Rendered height must be at least 1 px, was $height", height >= 1)
    assertEquals(1, height)
  }

  @Test
  fun normalPdfPage_preservesExpectedScalingBehavior() {
    val (width, height) = AndroidOcrPageDecoder.computePdfTargetDimensions(
      pageWidth = 600,
      pageHeight = 800,
      maxDimensionPx = 1_600,
    )

    assertEquals(1_200, width)
    assertEquals(1_600, height)
  }
}
