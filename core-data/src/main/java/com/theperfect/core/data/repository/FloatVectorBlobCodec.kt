package com.theperfect.core.data.repository

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Deterministic little-endian IEEE-754 FloatArray <-> ByteArray BLOB codec for SQLCipher storage.
 * Rejects NaN/Infinity and mismatched byte lengths to preserve vector integrity.
 */
object FloatVectorBlobCodec {

  private const val BYTES_PER_FLOAT: Int = 4
  const val MAX_DIMENSION: Int = 65_536

  fun encode(vector: FloatArray): ByteArray {
    require(vector.isNotEmpty()) { "Cannot encode an empty embedding vector." }
    require(vector.size <= MAX_DIMENSION) { "Embedding vector dimension exceeds maximum ($MAX_DIMENSION)." }
    val buffer = ByteBuffer.allocate(vector.size * BYTES_PER_FLOAT)
      .order(ByteOrder.LITTLE_ENDIAN)
    for (value in vector) {
      require(value.isFinite()) { "Embedding vector contains non-finite float value." }
      buffer.putFloat(value)
    }
    return buffer.array()
  }

  fun decode(
    blob: ByteArray,
    expectedDimension: Int,
  ): FloatArray {
    require(expectedDimension in 1..MAX_DIMENSION) {
      "expectedDimension must be in 1..$MAX_DIMENSION."
    }
    val expectedBytes = expectedDimension.toLong() * BYTES_PER_FLOAT.toLong()
    require(blob.size.toLong() == expectedBytes) {
      "Vector BLOB size mismatch: expected $expectedBytes bytes for dim=$expectedDimension, got ${blob.size}."
    }
    val buffer = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
    val result = FloatArray(expectedDimension)
    for (i in 0 until expectedDimension) {
      val value = buffer.getFloat()
      require(value.isFinite()) { "Decoded vector contains non-finite float value at index $i." }
      result[i] = value
    }
    return result
  }
}
