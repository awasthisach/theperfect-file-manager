package com.theperfect.core.search

import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingModelReadiness
import com.theperfect.core.model.search.EmbeddingVectorRecord
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.ImageEmbeddingProvider
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.search.SearchReadinessState
import com.theperfect.core.model.search.TextEmbeddingProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase S3 deterministic unit tests using fake text/image embedding providers.
 * Real on-device model inference remains NOT VERIFIED until S-3 legal sign-off and device run.
 */
class SemanticEmbeddingIndexerAndSearchTest {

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

  /**
   * Deterministic test-only fake text embedding provider mapping 3 conceptual axes:
   * [0] = finance/tax/रसीद, [1] = travel/beach/यात्रा, [2] = medical/health/दवा.
   */
  private class DeterministicFakeTextProvider(
    override val modelId: String = "fake-test-text-v1",
  ) : TextEmbeddingProvider {
    override val providerId: String = "fake_test_text"
    override val vectorDimension: Int = 3
    override val readiness: EmbeddingModelReadiness = EmbeddingModelReadiness.READY
    var embedCalls: Int = 0

    override suspend fun embedText(text: String): FloatArray {
      embedCalls++
      val lower = text.lowercase()
      val finance = listOf("invoice", "receipt", "tax", "bill", "रसीद", "कर").count { lower.contains(it) }.toFloat()
      val travel = listOf("beach", "flight", "sunset", "ticket", "यात्रा").count { lower.contains(it) }.toFloat()
      val medical = listOf("prescription", "doctor", "medicine", "दवा").count { lower.contains(it) }.toFloat()
      return if (finance == 0f && travel == 0f && medical == 0f) {
        floatArrayOf(0.1f, 0.1f, 0.1f)
      } else {
        floatArrayOf(finance + 0.05f, travel + 0.05f, medical + 0.05f)
      }
    }
  }

  /**
   * Deterministic test-only fake image embedding provider sharing a 3D concept space with text queries.
   */
  private class DeterministicFakeImageProvider(
    override val modelId: String = "fake-test-image-v1",
  ) : ImageEmbeddingProvider {
    override val providerId: String = "fake_test_image"
    override val vectorDimension: Int = 3
    override val readiness: EmbeddingModelReadiness = EmbeddingModelReadiness.READY

    override suspend fun embedImageBytes(
      imageBytes: ByteArray,
      mimeType: String,
    ): FloatArray {
      val tag = imageBytes.decodeToString().lowercase()
      return when {
        tag.contains("sunset") -> floatArrayOf(0.05f, 0.99f, 0.05f)
        tag.contains("receipt") -> floatArrayOf(0.99f, 0.05f, 0.05f)
        else -> floatArrayOf(0.05f, 0.05f, 0.99f)
      }
    }

    override suspend fun embedImageQueryText(query: String): FloatArray {
      val lower = query.lowercase()
      return when {
        lower.contains("sunset") || lower.contains("beach") -> floatArrayOf(0.05f, 0.99f, 0.05f)
        lower.contains("receipt") || lower.contains("invoice") -> floatArrayOf(0.99f, 0.05f, 0.05f)
        else -> floatArrayOf(0.05f, 0.05f, 0.99f)
      }
    }
  }

  private val policy = IndexScanPolicy(
    vaultRootPaths = setOf("/data/user/0/com.theperfectfilemanager/files/vault"),
  )

  @Test
  fun textAndImageSearch_rankRelevantMatchesAndExcludeVaultFiles() = runTest {
    val inventory = InMemoryInventoryStore()
    val ocr = InMemoryOcrStore()
    val embeddings = InMemoryEmbeddingStore()
    val textProvider = DeterministicFakeTextProvider()
    val imageProvider = DeterministicFakeImageProvider()

    val receiptImg = IndexedFileMetadata(
      canonicalPath = "/storage/primary/DCIM/receipt_hindi.png",
      volumeId = "primary",
      displayName = "receipt_hindi.png",
      mimeType = "image/png",
      mediaType = IndexableMediaType.IMAGE,
      sizeBytes = 2048,
      lastModifiedEpochMs = 1000,
      indexedAtEpochMs = 2000,
    )
    val beachImg = IndexedFileMetadata(
      canonicalPath = "/storage/sdcard1/Photos/goa_sunset.jpg",
      volumeId = "sdcard1",
      displayName = "goa_sunset.jpg",
      mimeType = "image/jpeg",
      mediaType = IndexableMediaType.IMAGE,
      sizeBytes = 4096,
      lastModifiedEpochMs = 1100,
      indexedAtEpochMs = 2000,
    )
    val medicalNote = IndexedFileMetadata(
      canonicalPath = "/storage/primary/Documents/prescription.txt",
      volumeId = "primary",
      displayName = "prescription.txt",
      mimeType = "text/plain",
      mediaType = IndexableMediaType.TEXT,
      sizeBytes = 512,
      lastModifiedEpochMs = 1200,
      indexedAtEpochMs = 2000,
    )
    val vaultSecret = IndexedFileMetadata(
      canonicalPath = "/data/user/0/com.theperfectfilemanager/files/vault/tax_secret.txt",
      volumeId = "internal",
      displayName = "tax_secret.txt",
      mimeType = "text/plain",
      mediaType = IndexableMediaType.TEXT,
      sizeBytes = 512,
      lastModifiedEpochMs = 1300,
      indexedAtEpochMs = 2000,
    )

    listOf(receiptImg, beachImg, medicalNote, vaultSecret).forEach { inventory.upsertFile(it) }
    ocr.upsertOcrRecord(
      OcrTextRecord(
        canonicalPath = receiptImg.canonicalPath,
        sourceSizeBytes = receiptImg.sizeBytes,
        sourceLastModifiedEpochMs = receiptImg.lastModifiedEpochMs,
        status = OcrReadinessState.READY,
        extractedText = "बिजली बिल रसीद tax invoice payment",
        detectedScripts = setOf(OcrScript.DEVANAGARI, OcrScript.LATIN),
        pagesProcessed = 1,
        pagesTotal = 1,
        updatedAtEpochMs = 2100,
      )
    )

    val plainTexts = mapOf(
      medicalNote.canonicalPath to "Doctor prescription medicine dosage दवा",
      vaultSecret.canonicalPath to "tax invoice receipt bill secret",
    )
    val imageBytes = mapOf(
      receiptImg.canonicalPath to "receipt-image-bytes".encodeToByteArray(),
      beachImg.canonicalPath to "sunset-beach-bytes".encodeToByteArray(),
    )

    val indexer = SemanticEmbeddingIndexer(
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      textProvider = textProvider,
      imageProvider = imageProvider,
      plainTextReader = { plainTexts[it.canonicalPath] },
      imageBytesReader = { imageBytes[it.canonicalPath] },
    )

    val summary = indexer.indexPendingFiles(policy = policy, nowEpochMs = 3000)
    assertEquals(EmbeddingModelReadiness.READY, summary.textModelReadiness)
    assertEquals(EmbeddingModelReadiness.READY, summary.imageModelReadiness)
    assertEquals("Vault file must be rejected during embedding indexing", 1, summary.vaultRejectedCount)
    assertEquals(3, summary.filesEmbeddedCount)

    // Incremental re-run must skip unchanged files with zero extra embed calls.
    val callsAfterFirstRun = textProvider.embedCalls
    val secondSummary = indexer.indexPendingFiles(policy = policy, nowEpochMs = 3100)
    assertEquals(0, secondSummary.filesEmbeddedCount)
    assertEquals(3, secondSummary.unchangedFileCount)
    assertEquals(callsAfterFirstRun, textProvider.embedCalls)

    // Even if a tampered embedding for a vault path were manually injected, search must exclude it.
    embeddings.replaceEmbeddingsForFile(
      canonicalPath = vaultSecret.canonicalPath,
      modality = EmbeddingModality.TEXT,
      records = listOf(
        EmbeddingVectorRecord(
          canonicalPath = vaultSecret.canonicalPath,
          chunkIndex = 0,
          modality = EmbeddingModality.TEXT,
          modelId = textProvider.modelId,
          vector = floatArrayOf(1f, 0f, 0f),
          sourceSizeBytes = 512,
          sourceLastModifiedEpochMs = 1300,
          updatedAtEpochMs = 3200,
        )
      ),
    )

    val engine = LocalSemanticSearchEngine(
      fileInventoryStore = inventory,
      embeddingIndexStore = embeddings,
      textProvider = textProvider,
      imageProvider = imageProvider,
    )

    val taxQuery = engine.searchText(query = "रसीद tax receipt", policy = policy, maxResults = 10)
    assertEquals(SearchReadinessState.PARTIALLY_READY, taxQuery.readiness)
    assertTrue("Vault path must never appear in search hits", taxQuery.hits.none { it.canonicalPath.contains("/vault/") })
    assertEquals(receiptImg.canonicalPath, taxQuery.hits.first().canonicalPath)

    val beachQuery = engine.searchImagesByText(query = "beach sunset", policy = policy, maxResults = 1)
    assertEquals(SearchReadinessState.READY, beachQuery.readiness)
    assertEquals("Result limit maxResults=1 must be enforced", 1, beachQuery.hits.size)
    assertEquals(beachImg.canonicalPath, beachQuery.hits.first().canonicalPath)

    // One-action index deletion removes all embeddings, OCR records, and file metadata.
    indexer.deleteEntireSearchIndex()
    assertTrue(embeddings.getAllEmbeddings().isEmpty())
    assertTrue(ocr.getAllOcrRecords().isEmpty())
    assertTrue(inventory.getAllIndexedFiles().isEmpty())
  }

  @Test
  fun licenseGatedDefaultProviders_reportUnverifiedStopAndNeverWriteFakeVectors() = runTest {
    val inventory = InMemoryInventoryStore()
    val ocr = InMemoryOcrStore()
    val embeddings = InMemoryEmbeddingStore()

    inventory.upsertFile(
      IndexedFileMetadata(
        canonicalPath = "/storage/primary/Documents/notes.txt",
        volumeId = "primary",
        displayName = "notes.txt",
        mimeType = "text/plain",
        mediaType = IndexableMediaType.TEXT,
        sizeBytes = 128,
        lastModifiedEpochMs = 1000,
        indexedAtEpochMs = 2000,
      )
    )

    val textProvider = LicenseGatedTextEmbeddingProvider()
    val imageProvider = LicenseGatedImageEmbeddingProvider()

    val indexer = SemanticEmbeddingIndexer(
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      textProvider = textProvider,
      imageProvider = imageProvider,
      plainTextReader = { "Hello world नमस्ते" },
    )

    val summary = indexer.indexPendingFiles(policy = policy, nowEpochMs = 3000)
    assertEquals(EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP, summary.textModelReadiness)
    assertEquals(EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP, summary.imageModelReadiness)
    assertEquals(0, summary.filesEmbeddedCount)
    assertTrue("Unlicensed provider must write zero fake embeddings", embeddings.getAllEmbeddings().isEmpty())

    val engine = LocalSemanticSearchEngine(
      fileInventoryStore = inventory,
      embeddingIndexStore = embeddings,
      textProvider = textProvider,
      imageProvider = imageProvider,
    )
    val result = engine.searchText(query = "hello", policy = policy)
    assertEquals(SearchReadinessState.NOT_SUPPORTED, result.readiness)
    assertEquals(EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP, result.modelReadiness)
    assertTrue(result.hits.isEmpty())
  }
}
