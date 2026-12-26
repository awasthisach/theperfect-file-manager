package com.theperfect.core.data

import com.theperfect.core.data.repository.FloatVectorBlobCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FloatVectorBlobCodecTest {

  @Test
  fun encodeAndDecode_roundTripsExactFloatValues() {
    val input = floatArrayOf(0.0f, 1.0f, -0.5f, 0.70710677f, -0.70710677f, 123.456f)
    val blob = FloatVectorBlobCodec.encode(input)
    assertEquals(input.size * 4, blob.size)
    val decoded = FloatVectorBlobCodec.decode(blob, expectedDimension = input.size)
    assertArrayEquals(input, decoded, 0.0f)
  }

  @Test(expected = IllegalArgumentException::class)
  fun encode_rejectsEmptyVector() {
    FloatVectorBlobCodec.encode(FloatArray(0))
  }

  @Test(expected = IllegalArgumentException::class)
  fun encode_rejectsNaN() {
    FloatVectorBlobCodec.encode(floatArrayOf(0.5f, Float.NaN))
  }

  @Test(expected = IllegalArgumentException::class)
  fun encode_rejectsInfinity() {
    FloatVectorBlobCodec.encode(floatArrayOf(0.5f, Float.POSITIVE_INFINITY))
  }

  @Test(expected = IllegalArgumentException::class)
  fun decode_rejectsMismatchedByteLength() {
    val blob = FloatVectorBlobCodec.encode(floatArrayOf(1f, 2f, 3f))
    FloatVectorBlobCodec.decode(blob, expectedDimension = 4)
  }

  @Test(expected = IllegalArgumentException::class)
  fun decode_rejectsIntOverflowDimension() {
    // 0x4000_0001 * 4 overflows 32-bit Int to 4.
    FloatVectorBlobCodec.decode(ByteArray(4), expectedDimension = 0x4000_0001)
  }

  @Test(expected = IllegalArgumentException::class)
  fun encode_rejectsDimensionAboveMaxCap() {
    FloatVectorBlobCodec.encode(FloatArray(FloatVectorBlobCodec.MAX_DIMENSION + 1) { 0f })
  }
}
