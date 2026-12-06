package com.theperfect.core.search

/**
 * Deterministic, bounded Unicode text chunker for long documents and OCR outputs (Phase S3).
 *
 * - Produces bounded overlapping chunks so long files map to multiple rows in `embedding_vectors`.
 * - Avoids splitting UTF-16 surrogate pairs and prefers whitespace boundaries when available.
 * - Caps total chunks per file to prevent unbounded memory/storage growth.
 */
class TextChunker(
  val maxChunkChars: Int = DEFAULT_MAX_CHUNK_CHARS,
  val overlapChars: Int = DEFAULT_OVERLAP_CHARS,
  val maxChunksPerFile: Int = DEFAULT_MAX_CHUNKS_PER_FILE,
) {
  init {
    require(maxChunkChars >= 32) { "maxChunkChars must be at least 32." }
    require(overlapChars in 0 until maxChunkChars) {
      "overlapChars must be in 0 until maxChunkChars."
    }
    require(maxChunksPerFile >= 1) { "maxChunksPerFile must be at least 1." }
  }

  fun chunk(rawText: String): List<String> {
    val normalized = normalizeWhitespace(rawText)
    if (normalized.isEmpty()) return emptyList()
    if (normalized.length <= maxChunkChars) return listOf(normalized)

    val chunks = mutableListOf<String>()
    var start = 0
    val totalLen = normalized.length

    while (start < totalLen && chunks.size < maxChunksPerFile) {
      var end = minOf(start + maxChunkChars, totalLen)
      if (end < totalLen) {
        // Avoid splitting a UTF-16 surrogate pair.
        if (Character.isHighSurrogate(normalized[end - 1]) && Character.isLowSurrogate(normalized[end])) {
          end--
        }
        // Prefer breaking at the last whitespace inside the upper half of the chunk.
        val minPreferredBreak = start + (maxChunkChars / 2)
        val lastSpace = normalized.lastIndexOf(' ', end - 1)
        if (lastSpace > minPreferredBreak) {
          end = lastSpace
        }
      }

      val piece = normalized.substring(start, end).trim()
      if (piece.isNotEmpty()) {
        chunks.add(piece)
      }

      if (end >= totalLen) break
      val nextStart = maxOf(start + 1, end - overlapChars)
      start = if (nextStart < totalLen && Character.isLowSurrogate(normalized[nextStart])) {
        nextStart + 1
      } else {
        nextStart
      }
      while (start < totalLen && normalized[start] == ' ') {
        start++
      }
    }

    return chunks
  }

  private fun normalizeWhitespace(input: String): String {
    val out = StringBuilder(input.length)
    var inWhitespace = false
    for (ch in input) {
      if (ch.isWhitespace()) {
        if (!inWhitespace && out.isNotEmpty()) {
          out.append(' ')
          inWhitespace = true
        }
      } else {
        out.append(ch)
        inWhitespace = false
      }
    }
    return out.toString().trim()
  }

  companion object {
    const val DEFAULT_MAX_CHUNK_CHARS: Int = 800
    const val DEFAULT_OVERLAP_CHARS: Int = 120
    const val DEFAULT_MAX_CHUNKS_PER_FILE: Int = 64
  }
}
