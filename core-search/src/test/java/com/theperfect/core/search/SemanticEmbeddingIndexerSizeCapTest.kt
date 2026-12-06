package com.theperfect.core.search

import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingModelReadiness
import com.theperfect.core.model.search.EmbeddingVectorRecord
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.ImageEmbeddingProvider
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexSkipReason
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.search.SkippedFileRecord
import com.theperfect.core.model.search.TextEmbeddingProvider
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Verifies that SemanticEmbeddingIndexer enforces a 10 MB per-file read cap before reading text or
 * image files into memory, skips oversized files without crashing, and preserves small-file and
 * vault-exclusion behavior.
 */
class SemanticEmbeddingIndexerSizeCapTest {

  private class InMemoryInventoryStore : FileInventoryStore {
    private val map = linkedMapOf<String, IndexedFileMetadata>()
    private val flow = MutableStateFlow<List<IndexedFileMetadata>>(emptyList())
    override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> = flow
    override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> = map.values.toList()
    override suspend fun upsertFile(record: IndexedFileMetadata) {
      map[record.canonicalPath] = record
      flow.value = map.values.toList()
    }
    override suspend fun deleteByCanonicalPath(canonicalPath: String) {
      map.remove(canonicalPath)
      flow.value = map.values.toList()
    }
    override suspend fun deleteAll() {
      map.clear()
      flow.value = emptyList()
    }
  }

  private class InMemoryOcrStore : OcrTextStore {
    private val map = linkedMapOf<String, OcrTextRecord>()
    private val flow = MutableStateFlow<List<OcrTextRecord>>(emptyList())
    override fun observeAllOcrRecords(): Flow<List<OcrTextRecord>> = flow
    override suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord? = map[canonicalPath]
    override suspend fun getAllOcrRecords(): List<OcrTextRecord> = map.values.toList()
    override suspend fun upsertOcrRecord(record: OcrTextRecord) {
      map[record.canonicalPath] = record
      flow.value = map.values.toList()
    }
    override suspend fun deleteByCanonicalPath(canonicalPath: String) {
      map.remove(canonicalPath)
      flow.value = map.values.toList()
    }
    override suspend fun deleteAll() {
      map.clear()
      flow.value = emptyList()
    }
  }

  private class InMemoryEmbeddingStore : EmbeddingIndexStore {
    private val rows = mutableListOf<EmbeddingVectorRecord>()
    private val countFlow = MutableStateFlow(0)
    override fun observeEmbeddingCount(): Flow<Int> = countFlow
    override suspend fun getEmbeddingsForFile(canonicalPath: String): List<EmbeddingVectorRecord> =
      rows.filter { it.canonicalPath == canonicalPath }
    override suspend fun getEmbeddingsByModality(modality: EmbeddingModality): List<EmbeddingVectorRecord> =
      rows.filter { it.modality == modality }
    override suspend fun getAllEmbeddings(): List<EmbeddingVectorRecord> = rows.toList()
    override suspend fun replaceEmbeddingsForFile(
      canonicalPath: String,
      modality: EmbeddingModality,
      records: List<EmbeddingVectorRecord>,
    ) {
      rows.removeAll { it.canonicalPath == canonicalPath && it.modality == modality }
      rows.addAll(records)
      countFlow.value = rows.size
    }
    override suspend fun deleteByCanonicalPath(canonicalPath: String) {
      rows.removeAll { it.canonicalPath == canonicalPath }
      countFlow.value = rows.size
    }
    override suspend fun deleteAll() {
      rows.clear()
      countFlow.value = 0
    }
  }

  private class RecordingTextProvider : TextEmbeddingProvider {
    override val providerId: String = "recording_text"
    override val modelId: String = "recording-text-v1"
    override val vectorDimension: Int = 3
    override val readiness: EmbeddingModelReadiness = EmbeddingModelReadiness.READY
    var embedCalls: Int = 0

    override suspend fun embedText(text: String): FloatArray {
      embedCalls++
      return floatArrayOf(1f, 0f, 0f)
    }
  }

  private class RecordingImageProvider : ImageEmbeddingProvider {
    override val providerId: String = "recording_image"
    override val modelId: String = "recording-image-v1"
    override val vectorDimension: Int = 3
    override val readiness: EmbeddingModelReadiness = EmbeddingModelReadiness.READY
    var embedCalls: Int = 0

    override suspend fun embedImageBytes(imageBytes: ByteArray, mimeType: String): FloatArray {
      embedCalls++
      return floatArrayOf(0f, 1f, 0f)
    }
  }

  @Test
  fun indexPendingFiles_skipsFilesExceeding10MbLimitWithoutReading_andKeepsSmallAndVaultBehavior() =
    runTest {
      val tenMbPlusOne = 10L * 1024L * 1024L + 1L
      val tempDir = Files.createTempDirectory("indexer_size_cap_test").toFile()
      try {
        val vaultDir = File(tempDir, "vault").apply { mkdirs() }
        val smallText = File(tempDir, "small_note.txt").apply {
          writeText("hello normal receipt text", Charsets.UTF_8)
        }
        val smallImage = File(tempDir, "small_photo.png").apply {
          writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val oversizedText = File(tempDir, "oversized_note.txt").apply {
          RandomAccessFile(this, "rw").use { it.setLength(tenMbPlusOne) }
        }
        val oversizedImageWithStaleMetadata = File(tempDir, "oversized_photo.png").apply {
          RandomAccessFile(this, "rw").use { it.setLength(tenMbPlusOne) }
        }
        val vaultFile = File(vaultDir, "secret.txt").apply {
          writeText("vault secret text", Charsets.UTF_8)
        }

        val inventory = InMemoryInventoryStore()
        val ocr = InMemoryOcrStore()
        val embeddings = InMemoryEmbeddingStore()
        val textProvider = RecordingTextProvider()
        val imageProvider = RecordingImageProvider()

        listOf(
          IndexedFileMetadata(
            canonicalPath = smallText.canonicalPath,
            volumeId = "primary",
            displayName = smallText.name,
            mimeType = "text/plain",
            mediaType = IndexableMediaType.TEXT,
            sizeBytes = smallText.length(),
            lastModifiedEpochMs = 1000L,
            indexedAtEpochMs = 2000L,
          ),
          IndexedFileMetadata(
            canonicalPath = smallImage.canonicalPath,
            volumeId = "primary",
            displayName = smallImage.name,
            mimeType = "image/png",
            mediaType = IndexableMediaType.IMAGE,
            sizeBytes = smallImage.length(),
            lastModifiedEpochMs = 1000L,
            indexedAtEpochMs = 2000L,
          ),
          IndexedFileMetadata(
            canonicalPath = oversizedText.canonicalPath,
            volumeId = "primary",
            displayName = oversizedText.name,
            mimeType = "text/plain",
            mediaType = IndexableMediaType.TEXT,
            sizeBytes = tenMbPlusOne,
            lastModifiedEpochMs = 1000L,
            indexedAtEpochMs = 2000L,
          ),
          IndexedFileMetadata(
            canonicalPath = oversizedImageWithStaleMetadata.canonicalPath,
            volumeId = "primary",
            displayName = oversizedImageWithStaleMetadata.name,
            mimeType = "image/png",
            mediaType = IndexableMediaType.IMAGE,
            // Stale smaller metadata forces on-disk size check before reading bytes.
            sizeBytes = 512L,
            lastModifiedEpochMs = 1000L,
            indexedAtEpochMs = 2000L,
          ),
          IndexedFileMetadata(
            canonicalPath = vaultFile.canonicalPath,
            volumeId = "internal",
            displayName = vaultFile.name,
            mimeType = "text/plain",
            mediaType = IndexableMediaType.TEXT,
            sizeBytes = vaultFile.length(),
            lastModifiedEpochMs = 1000L,
            indexedAtEpochMs = 2000L,
          ),
        ).forEach { inventory.upsertFile(it) }

        val policy = IndexScanPolicy(vaultRootPaths = setOf(vaultDir.canonicalPath))
        val indexer = SemanticEmbeddingIndexer(
          fileInventoryStore = inventory,
          ocrTextStore = ocr,
          embeddingIndexStore = embeddings,
          textProvider = textProvider,
          imageProvider = imageProvider,
        )

        val summary = indexer.indexPendingFiles(policy = policy, nowEpochMs = 3000L)

        assertEquals(10L * 1024L * 1024L, SemanticEmbeddingIndexer.MAX_INDEXABLE_BYTES)
        assertEquals("Vault file must still be rejected", 1, summary.vaultRejectedCount)
        assertEquals("Only small text and small image should be embedded", 2, summary.filesEmbeddedCount)
        assertEquals("Oversized text and image must be skipped", 2, summary.skippedFileCount)
        assertEquals(
          listOf(
            SkippedFileRecord(
              path = oversizedText.canonicalPath,
              reason = IndexSkipReason.EXCEEDS_SIZE_LIMIT,
            ),
            SkippedFileRecord(
              path = oversizedImageWithStaleMetadata.canonicalPath,
              reason = IndexSkipReason.EXCEEDS_SIZE_LIMIT,
            ),
          ),
          summary.skippedFiles,
        )
        assertEquals("Oversized text must not be read or embedded", 1, textProvider.embedCalls)
        assertEquals("Oversized image must not be read or embedded", 1, imageProvider.embedCalls)
        assertEquals(0, summary.failedFileCount)
      } finally {
        tempDir.deleteRecursively()
      }
    }

  @Test
  fun readBoundedBytes_returnsBytesAtLimit_andReturnsNullAboveLimit() {
    val tempDir = Files.createTempDirectory("bounded_bytes_test").toFile()
    try {
      val exactFile = File(tempDir, "exact.bin").apply { writeBytes(byteArrayOf(10, 20, 30, 40)) }
      val overFile = File(tempDir, "over.bin").apply { writeBytes(byteArrayOf(10, 20, 30, 40, 50)) }

      assertArrayEquals(
        byteArrayOf(10, 20, 30, 40),
        SemanticEmbeddingIndexer.readBoundedBytes(exactFile, maxBytes = 4L),
      )
      assertNull(
        "File exceeding maxBytes by 1 byte must not be read",
        SemanticEmbeddingIndexer.readBoundedBytes(overFile, maxBytes = 4L),
      )
    } finally {
      tempDir.deleteRecursively()
    }
  }
}
