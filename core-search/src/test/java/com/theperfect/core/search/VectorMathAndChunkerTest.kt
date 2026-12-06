package com.theperfect.core.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VectorMathAndChunkerTest {

  @Test
  fun l2Normalize_producesUnitVectorAndRejectsInvalidInputs() {
    val normalized = VectorMath.l2Normalize(floatArrayOf(3f, 4f))
    assertNotNull(normalized)
    assertEquals(0.6f, normalized!![0], 1e-5f)
    assertEquals(0.8f, normalized[1], 1e-5f)

    assertNull(VectorMath.l2Normalize(FloatArray(0)))
    assertNull(VectorMath.l2Normalize(floatArrayOf(0f, 0f, 0f)))
    assertNull(VectorMath.l2Normalize(floatArrayOf(1f, Float.NaN)))
    assertNull(VectorMath.l2Normalize(floatArrayOf(1f, Float.NEGATIVE_INFINITY)))
  }

  @Test
  fun cosineSimilarity_computesExactAngles() {
    assertEquals(1.0f, VectorMath.cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(5f, 0f)), 1e-5f)
    assertEquals(0.0f, VectorMath.cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-5f)
    assertEquals(-1.0f, VectorMath.cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(-2f, 0f)), 1e-5f)
  }

  @Test
  fun textChunker_splitsLongBilingualTextWithOverlapAndRespectsMaxCap() {
    val chunker = TextChunker(maxChunkChars = 64, overlapChars = 16, maxChunksPerFile = 5)
    val text = buildString {
      repeat(12) { idx ->
        append("रसीद संख्या $idx invoice tax receipt payment confirmation. ")
      }
    }

    val chunks = chunker.chunk(text)
    assertEquals("Chunks must be capped at maxChunksPerFile", 5, chunks.size)
    assertTrue("Every chunk must be non-empty and <= maxChunkChars", chunks.all { it.isNotEmpty() && it.length <= 64 })
    assertTrue("First chunk must preserve Devanagari text", chunks.first().contains("रसीद"))
  }

  @Test
  fun textChunker_returnsEmptyForBlankInput() {
    val chunker = TextChunker()
    assertTrue(chunker.chunk("   \n\t  ").isEmpty())
  }
}
