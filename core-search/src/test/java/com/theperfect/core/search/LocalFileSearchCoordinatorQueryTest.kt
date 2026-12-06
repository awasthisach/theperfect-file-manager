package com.theperfect.core.search

import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingVectorRecord
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.search.SearchMatchType
import com.theperfect.core.model.search.SearchReadinessState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies that local search queries and embedding indexing avoid loading entire tables via getAll*
 * while preserving filename matching, OCR matching, result limits, and defensive vault exclusion.
 */
class LocalFileSearchCoordinatorQueryTest {

  private class CountingInventoryStore : FileInventoryStore {
    val map = linkedMapOf<String, IndexedFileMetadata>()
    private val flow = MutableStateFlow<List<IndexedFileMetadata>>(emptyList())
    var getAllIndexedFilesCalls: Int = 0

    override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> = flow

    override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> {
      getAllIndexedFilesCalls++
      return map.values.toList()
    }

    override suspend fun countIndexedFiles(): Int = map.size

    override suspend fun getIndexedFilesByPaths(canonicalPaths: Collection<String>): List<IndexedFileMetadata> =
      canonicalPaths.mapNotNull { map[it] }

    override suspend fun searchByDisplayName(
      query: String,
      limit: Int,
      afterCanonicalPath: String,
    ): List<IndexedFileMetadata> {
      if (limit <= 0) return emptyList()
      val needle = query.lowercase()
      return map.values
        .asSequence()
        .filter { it.canonicalPath > afterCanonicalPath && it.displayName.lowercase().contains(needle) }
        .sortedBy { it.canonicalPath }
        .take(limit)
        .toList()
    }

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

  private class CountingOcrStore : OcrTextStore {
    val map = linkedMapOf<String, OcrTextRecord>()
    private val flow = MutableStateFlow<List<OcrTextRecord>>(emptyList())
    var getAllOcrRecordsCalls: Int = 0

    override fun observeAllOcrRecords(): Flow<List<OcrTextRecord>> = flow

    override suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord? = map[canonicalPath]

    override suspend fun getAllOcrRecords(): List<OcrTextRecord> {
      getAllOcrRecordsCalls++
      return map.values.toList()
    }

    override suspend fun searchReadyByExtractedText(
      query: String,
      limit: Int,
      afterCanonicalPath: String,
    ): List<OcrTextRecord> {
      if (limit <= 0) return emptyList()
      val needle = query.lowercase()
      return map.values
        .asSequence()
        .filter {
          it.status == OcrReadinessState.READY &&
            it.canonicalPath > afterCanonicalPath &&
            it.extractedText.lowercase().contains(needle)
        }
        .sortedBy { it.canonicalPath }
        .take(limit)
        .toList()
    }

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

  private class CountingEmbeddingStore : EmbeddingIndexStore {
    val rows = mutableListOf<EmbeddingVectorRecord>()
    private val countFlow = MutableStateFlow(0)
    var getAllEmbeddingsCalls: Int = 0

    override fun observeEmbeddingCount(): Flow<Int> = countFlow

    override suspend fun getEmbeddingsForFile(canonicalPath: String): List<EmbeddingVectorRecord> =
      rows.filter { it.canonicalPath == canonicalPath }

    override suspend fun getEmbeddingsByModality(modality: EmbeddingModality): List<EmbeddingVectorRecord> =
      rows.filter { it.modality == modality }

    override suspend fun getAllEmbeddings(): List<EmbeddingVectorRecord> {
      getAllEmbeddingsCalls++
      return rows.toList()
    }

    override suspend fun countEmbeddedFiles(): Int =
      rows.asSequence().map { it.canonicalPath }.distinct().count()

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

  private val policy = IndexScanPolicy(
    vaultRootPaths = setOf("/data/user/0/com.theperfectfilemanager/files/vault"),
  )

  @Test
  fun search_doesNotCallGetAll_andPreservesFilenameOcrVaultExclusionAndLimit() = runTest {
    val inventory = CountingInventoryStore()
    val ocr = CountingOcrStore()
    val embeddings = CountingEmbeddingStore()

    val vaultFile = IndexedFileMetadata(
      canonicalPath = "/data/user/0/com.theperfectfilemanager/files/vault/tax_secret.pdf",
      volumeId = "internal",
      displayName = "tax_secret.pdf",
      mimeType = "application/pdf",
      mediaType = IndexableMediaType.PDF,
      sizeBytes = 1024,
      lastModifiedEpochMs = 1000,
      indexedAtEpochMs = 2000,
    )
    val taxFile1 = IndexedFileMetadata(
      canonicalPath = "/storage/primary/Docs/tax_2025.pdf",
      volumeId = "primary",
      displayName = "tax_2025.pdf",
      mimeType = "application/pdf",
      mediaType = IndexableMediaType.PDF,
      sizeBytes = 2048,
      lastModifiedEpochMs = 1000,
      indexedAtEpochMs = 2000,
    )
    val taxFile2 = IndexedFileMetadata(
      canonicalPath = "/storage/primary/Docs/tax_2026.pdf",
      volumeId = "primary",
      displayName = "tax_2026.pdf",
      mimeType = "application/pdf",
      mediaType = IndexableMediaType.PDF,
      sizeBytes = 4096,
      lastModifiedEpochMs = 1000,
      indexedAtEpochMs = 2000,
    )
    val scanFile = IndexedFileMetadata(
      canonicalPath = "/storage/primary/DCIM/scan_01.png",
      volumeId = "primary",
      displayName = "scan_01.png",
      mimeType = "image/png",
      mediaType = IndexableMediaType.IMAGE,
      sizeBytes = 2048,
      lastModifiedEpochMs = 1000,
      indexedAtEpochMs = 2000,
    )

    listOf(vaultFile, taxFile1, taxFile2, scanFile).forEach { inventory.upsertFile(it) }
    ocr.upsertOcrRecord(
      OcrTextRecord(
        canonicalPath = vaultFile.canonicalPath,
        sourceSizeBytes = 1024,
        sourceLastModifiedEpochMs = 1000,
        status = OcrReadinessState.READY,
        extractedText = "रसीद secret vault receipt",
        detectedScripts = setOf(OcrScript.DEVANAGARI, OcrScript.LATIN),
        pagesProcessed = 1,
        pagesTotal = 1,
        updatedAtEpochMs = 2100,
      )
    )
    ocr.upsertOcrRecord(
      OcrTextRecord(
        canonicalPath = scanFile.canonicalPath,
        sourceSizeBytes = 2048,
        sourceLastModifiedEpochMs = 1000,
        status = OcrReadinessState.READY,
        extractedText = "रसीद संख्या 108 electricity bill",
        detectedScripts = setOf(OcrScript.DEVANAGARI, OcrScript.LATIN),
        pagesProcessed = 1,
        pagesTotal = 1,
        updatedAtEpochMs = 2100,
      )
    )

    val coordinator = LocalFileSearchCoordinator(
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
    )

    // Filename query excludes vault and honors maxResults=1 even though /data/... sorts before /storage/...
    val taxLimited = coordinator.search(
      query = "tax",
      policy = policy,
      useSemanticMode = false,
      checkpoint = null,
      maxResults = 1,
    )
    assertEquals(SearchReadinessState.READY, taxLimited.readiness)
    assertEquals(1, taxLimited.results.size)
    assertEquals(SearchMatchType.FILENAME, taxLimited.results.first().matchType)
    assertEquals(taxFile1.canonicalPath, taxLimited.results.first().canonicalPath)

    // Filename query with default limit returns both safe tax files and excludes vault.
    val taxAll = coordinator.search(
      query = "tax",
      policy = policy,
      useSemanticMode = false,
      checkpoint = null,
    )
    assertEquals(listOf(taxFile1.canonicalPath, taxFile2.canonicalPath), taxAll.results.map { it.canonicalPath })
    assertTrue(taxAll.results.all { it.matchType == SearchMatchType.FILENAME })

    // OCR query matches Devanagari text on scan_01.png and excludes vault OCR entry.
    val ocrResult = coordinator.search(
      query = "रसीद",
      policy = policy,
      useSemanticMode = false,
      checkpoint = null,
      maxResults = 1,
    )
    assertEquals(1, ocrResult.results.size)
    assertEquals(SearchMatchType.OCR_TEXT, ocrResult.results.first().matchType)
    assertEquals(scanFile.canonicalPath, ocrResult.results.first().canonicalPath)
    assertTrue(ocrResult.results.first().matchedSnippet?.contains("रसीद") == true)

    assertEquals("getAllIndexedFiles must not be called on search", 0, inventory.getAllIndexedFilesCalls)
    assertEquals("getAllOcrRecords must not be called on search", 0, ocr.getAllOcrRecordsCalls)
    assertEquals("getAllEmbeddings must not be called on search", 0, embeddings.getAllEmbeddingsCalls)
  }

  @Test
  fun embeddingIndexer_doesNotCallGetAllEmbeddings() = runTest {
    val inventory = CountingInventoryStore()
    val ocr = CountingOcrStore()
    val embeddings = CountingEmbeddingStore()

    inventory.upsertFile(
      IndexedFileMetadata(
        canonicalPath = "/storage/primary/Docs/note.txt",
        volumeId = "primary",
        displayName = "note.txt",
        mimeType = "text/plain",
        mediaType = IndexableMediaType.TEXT,
        sizeBytes = 128,
        lastModifiedEpochMs = 1000,
        indexedAtEpochMs = 2000,
      )
    )

    val indexer = SemanticEmbeddingIndexer(
      fileInventoryStore = inventory,
      ocrTextStore = ocr,
      embeddingIndexStore = embeddings,
      textProvider = LicenseGatedTextEmbeddingProvider(),
      plainTextReader = { "sample content" },
    )

    indexer.indexPendingFiles(policy = policy, nowEpochMs = 3000)
    assertEquals("getAllEmbeddings must not be called during embedding indexing", 0, embeddings.getAllEmbeddingsCalls)
  }
}
