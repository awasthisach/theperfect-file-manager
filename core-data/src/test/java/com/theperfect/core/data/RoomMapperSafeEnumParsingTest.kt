package com.theperfect.core.data

import com.theperfect.core.data.dao.EmbeddingVectorDao
import com.theperfect.core.data.dao.IndexControlDao
import com.theperfect.core.data.dao.IndexedFileDao
import com.theperfect.core.data.dao.OcrTextDao
import com.theperfect.core.data.entity.EmbeddingVectorEntity
import com.theperfect.core.data.entity.ExcludedFolderEntity
import com.theperfect.core.data.entity.IndexCheckpointEntity
import com.theperfect.core.data.entity.IndexedFileEntity
import com.theperfect.core.data.entity.OcrTextEntity
import com.theperfect.core.data.repository.FloatVectorBlobCodec
import com.theperfect.core.data.repository.RoomEmbeddingIndexStore
import com.theperfect.core.data.repository.RoomFileInventoryStore
import com.theperfect.core.data.repository.RoomIndexControlStore
import com.theperfect.core.data.repository.RoomOcrTextStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.IndexPauseReason
import com.theperfect.core.model.search.IndexRunStatus
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class RoomMapperSafeEnumParsingTest {

  @Test
  fun roomFileInventoryStore_unknownMediaType_fallsBackToDocumentWithoutThrowing() = runTest {
    val entities = listOf(
      IndexedFileEntity(
        canonicalPath = "/storage/emulated/0/docs/unknown.bin",
        volumeId = "primary",
        displayName = "unknown.bin",
        mimeType = "application/octet-stream",
        mediaType = "FUTURE_MEDIA_TYPE",
        sizeBytes = 128L,
        lastModifiedEpochMs = 1_000L,
        indexedAtEpochMs = 2_000L,
      ),
      IndexedFileEntity(
        canonicalPath = "/storage/emulated/0/photos/pic.jpg",
        volumeId = "primary",
        displayName = "pic.jpg",
        mimeType = "image/jpeg",
        mediaType = "IMAGE",
        sizeBytes = 256L,
        lastModifiedEpochMs = 1_500L,
        indexedAtEpochMs = 2_500L,
      ),
    )
    val store = RoomFileInventoryStore(FakeIndexedFileDao(entities))

    val fetched = store.getAllIndexedFiles()
    val observed = store.observeIndexedFiles().first()

    assertEquals(2, fetched.size)
    assertEquals(IndexableMediaType.DOCUMENT, fetched[0].mediaType)
    assertEquals(IndexableMediaType.IMAGE, fetched[1].mediaType)
    assertEquals(fetched, observed)
  }

  @Test
  fun roomOcrTextStore_unknownReadinessAndScripts_fallsBackWithoutThrowing() = runTest {
    val unknownOnly = OcrTextEntity(
      canonicalPath = "/storage/emulated/0/scans/corrupt.png",
      sourceSizeBytes = 512L,
      sourceLastModifiedEpochMs = 1_000L,
      readinessStatus = "CORRUPTED_STATUS",
      extractedText = "sample",
      detectedScripts = "UNKNOWN_SCRIPT_A, ,UNKNOWN_SCRIPT_B",
      pagesProcessed = 1,
      pagesTotal = 1,
      errorCode = null,
      updatedAtEpochMs = 2_000L,
    )
    val mixedScripts = OcrTextEntity(
      canonicalPath = "/storage/emulated/0/scans/mixed.png",
      sourceSizeBytes = 1024L,
      sourceLastModifiedEpochMs = 1_100L,
      readinessStatus = "READY",
      extractedText = "hello नमस्ते",
      detectedScripts = "LATIN,FUTURE_SCRIPT,DEVANAGARI",
      pagesProcessed = 1,
      pagesTotal = 1,
      errorCode = null,
      updatedAtEpochMs = 2_100L,
    )
    val store = RoomOcrTextStore(FakeOcrTextDao(listOf(unknownOnly, mixedScripts)))

    val corruptRecord = store.getOcrRecord(unknownOnly.canonicalPath)
    assertNotNull(corruptRecord)
    assertEquals(OcrReadinessState.NOT_SUPPORTED, corruptRecord!!.status)
    assertEquals(emptySet<OcrScript>(), corruptRecord.detectedScripts)

    val allRecords = store.getAllOcrRecords()
    val observedRecords = store.observeAllOcrRecords().first()
    assertEquals(2, allRecords.size)
    assertEquals(OcrReadinessState.READY, allRecords[1].status)
    assertEquals(setOf(OcrScript.LATIN, OcrScript.DEVANAGARI), allRecords[1].detectedScripts)
    assertEquals(allRecords, observedRecords)
  }

  @Test
  fun roomIndexControlStore_unknownStatusAndPauseReason_fallBackToIdleAndNoneWithoutThrowing() =
    runTest {
      val corruptedCheckpoint = IndexCheckpointEntity(
        id = IndexCheckpointEntity.SINGLETON_ID,
        status = "UNKNOWN_RUN_STATUS",
        pauseReason = "UNKNOWN_PAUSE_REASON",
        lastProcessedCanonicalPath = "/storage/emulated/0/docs/a.pdf",
        processedFilesCount = 3,
        totalFilesCount = 10,
        skippedFilesCount = 1,
        lastErrorCode = null,
        updatedAtEpochMs = 3_000L,
      )
      val store = RoomIndexControlStore(FakeIndexControlDao(corruptedCheckpoint))

      val fetched = store.getCheckpoint()
      val observed = store.observeCheckpoint().first()

      assertNotNull(fetched)
      assertEquals(IndexRunStatus.IDLE, fetched!!.status)
      assertEquals(IndexPauseReason.NONE, fetched.pauseReason)
      assertEquals(fetched, observed)
    }

  @Test
  fun roomIndexControlStore_validStatusAndPauseReason_stillParseAccurately() = runTest {
    val validCheckpoint = IndexCheckpointEntity(
      id = IndexCheckpointEntity.SINGLETON_ID,
      status = "PAUSED",
      pauseReason = "LOW_BATTERY",
      lastProcessedCanonicalPath = "/storage/emulated/0/docs/b.pdf",
      processedFilesCount = 4,
      totalFilesCount = 10,
      skippedFilesCount = 0,
      lastErrorCode = null,
      updatedAtEpochMs = 4_000L,
    )
    val store = RoomIndexControlStore(FakeIndexControlDao(validCheckpoint))

    val fetched = store.getCheckpoint()

    assertNotNull(fetched)
    assertEquals(IndexRunStatus.PAUSED, fetched!!.status)
    assertEquals(IndexPauseReason.LOW_BATTERY, fetched.pauseReason)
  }

  @Test
  fun roomEmbeddingIndexStore_unknownModality_fallsBackToTextWithoutThrowing() = runTest {
    val blob = FloatVectorBlobCodec.encode(floatArrayOf(0.5f, 0.5f))
    val entities = listOf(
      EmbeddingVectorEntity(
        canonicalPath = "/storage/emulated/0/docs/a.txt",
        chunkIndex = 0,
        modality = "AUDIO_FUTURE_MODALITY",
        modelId = "test-model-v1",
        vectorDimension = 2,
        vectorBlob = blob,
        sourceSizeBytes = 100L,
        sourceLastModifiedEpochMs = 1_000L,
        updatedAtEpochMs = 2_000L,
      ),
      EmbeddingVectorEntity(
        canonicalPath = "/storage/emulated/0/photos/b.jpg",
        chunkIndex = 0,
        modality = "IMAGE",
        modelId = "test-model-v1",
        vectorDimension = 2,
        vectorBlob = blob,
        sourceSizeBytes = 200L,
        sourceLastModifiedEpochMs = 1_100L,
        updatedAtEpochMs = 2_100L,
      ),
    )
    val store = RoomEmbeddingIndexStore(FakeEmbeddingVectorDao(entities))

    val allEmbeddings = store.getAllEmbeddings()
    val forUnknownFile = store.getEmbeddingsForFile("/storage/emulated/0/docs/a.txt")

    assertEquals(2, allEmbeddings.size)
    assertEquals(EmbeddingModality.TEXT, allEmbeddings[0].modality)
    assertEquals(EmbeddingModality.IMAGE, allEmbeddings[1].modality)
    assertEquals(1, forUnknownFile.size)
    assertEquals(EmbeddingModality.TEXT, forUnknownFile.single().modality)
  }

  @Test
  fun roomStores_escapeSqlLikeWildcards_andDelegateFilteredQueriesWithoutGetAll() = runTest {
    assertEquals("%100\\%\\_tax\\\\q%", RoomFileInventoryStore.toSqlLikePattern("100%_Tax\\Q"))
    assertEquals("%रसीद\\%108%", RoomOcrTextStore.toSqlLikePattern("रसीद%108"))

    val fileDao = FakeIndexedFileDao(
      listOf(
        IndexedFileEntity(
          canonicalPath = "/storage/emulated/0/docs/tax_2026.pdf",
          volumeId = "primary",
          displayName = "tax_2026.pdf",
          mimeType = "application/pdf",
          mediaType = "PDF",
          sizeBytes = 100L,
          lastModifiedEpochMs = 1_000L,
          indexedAtEpochMs = 2_000L,
        ),
      ),
    )
    val ocrDao = FakeOcrTextDao(
      listOf(
        OcrTextEntity(
          canonicalPath = "/storage/emulated/0/docs/tax_2026.pdf",
          sourceSizeBytes = 100L,
          sourceLastModifiedEpochMs = 1_000L,
          readinessStatus = "READY",
          extractedText = "रसीद 108",
          detectedScripts = "DEVANAGARI",
          pagesProcessed = 1,
          pagesTotal = 1,
          errorCode = null,
          updatedAtEpochMs = 2_000L,
        ),
      ),
    )
    val blob = FloatVectorBlobCodec.encode(floatArrayOf(1f, 0f))
    val embeddingDao = FakeEmbeddingVectorDao(
      listOf(
        EmbeddingVectorEntity(
          canonicalPath = "/storage/emulated/0/docs/tax_2026.pdf",
          chunkIndex = 0,
          modality = "TEXT",
          modelId = "m1",
          vectorDimension = 2,
          vectorBlob = blob,
          sourceSizeBytes = 100L,
          sourceLastModifiedEpochMs = 1_000L,
          updatedAtEpochMs = 2_000L,
        ),
        EmbeddingVectorEntity(
          canonicalPath = "/storage/emulated/0/docs/tax_2026.pdf",
          chunkIndex = 1,
          modality = "TEXT",
          modelId = "m1",
          vectorDimension = 2,
          vectorBlob = blob,
          sourceSizeBytes = 100L,
          sourceLastModifiedEpochMs = 1_000L,
          updatedAtEpochMs = 2_000L,
        ),
      ),
    )

    val fileStore = RoomFileInventoryStore(fileDao)
    val ocrStore = RoomOcrTextStore(ocrDao)
    val embeddingStore = RoomEmbeddingIndexStore(embeddingDao)

    assertEquals(1, fileStore.countIndexedFiles())
    assertEquals(1, fileStore.searchByDisplayName(query = "tax", limit = 5).size)
    assertEquals(1, fileStore.getIndexedFilesByPaths(listOf("/storage/emulated/0/docs/tax_2026.pdf")).size)
    assertEquals(1, ocrStore.searchReadyByExtractedText(query = "रसीद", limit = 5).size)
    assertEquals(1, embeddingStore.countEmbeddedFiles())
    assertEquals(0, fileDao.getAllCalls)
    assertEquals(0, ocrDao.getAllCalls)
    assertEquals(0, embeddingDao.getAllCalls)
  }

  private class FakeIndexedFileDao(
    private val rows: List<IndexedFileEntity>,
  ) : IndexedFileDao {
    var getAllCalls: Int = 0
    override suspend fun upsert(entity: IndexedFileEntity) = Unit
    override fun observeAll(): Flow<List<IndexedFileEntity>> = flowOf(rows)
    override suspend fun getAll(): List<IndexedFileEntity> {
      getAllCalls++
      return rows
    }
    override suspend fun countAll(): Int = rows.size
    override suspend fun getByPaths(canonicalPaths: List<String>): List<IndexedFileEntity> =
      rows.filter { it.canonicalPath in canonicalPaths }
    override suspend fun searchByDisplayName(
      queryPattern: String,
      afterCanonicalPath: String,
      limit: Int,
    ): List<IndexedFileEntity> = rows
      .filter { it.canonicalPath > afterCanonicalPath }
      .sortedBy { it.canonicalPath }
      .take(limit)
    override suspend fun deleteByPath(canonicalPath: String) = Unit
    override suspend fun deleteAll() = Unit
  }

  private class FakeOcrTextDao(
    private val rows: List<OcrTextEntity>,
  ) : OcrTextDao {
    var getAllCalls: Int = 0
    override suspend fun upsert(entity: OcrTextEntity) = Unit
    override fun observeAll(): Flow<List<OcrTextEntity>> = flowOf(rows)
    override suspend fun getByPath(canonicalPath: String): OcrTextEntity? =
      rows.firstOrNull { it.canonicalPath == canonicalPath }

    override suspend fun getAll(): List<OcrTextEntity> {
      getAllCalls++
      return rows
    }
    override suspend fun searchReadyByExtractedText(
      readyStatus: String,
      queryPattern: String,
      afterCanonicalPath: String,
      limit: Int,
    ): List<OcrTextEntity> = rows
      .filter { it.readinessStatus == readyStatus && it.canonicalPath > afterCanonicalPath }
      .sortedBy { it.canonicalPath }
      .take(limit)
    override suspend fun deleteByPath(canonicalPath: String) = Unit
    override suspend fun deleteAll() = Unit
  }

  private class FakeIndexControlDao(
    private val checkpoint: IndexCheckpointEntity?,
  ) : IndexControlDao {
    override fun observeCheckpoint(): Flow<IndexCheckpointEntity?> = flowOf(checkpoint)
    override suspend fun getCheckpoint(): IndexCheckpointEntity? = checkpoint
    override suspend fun upsertCheckpoint(entity: IndexCheckpointEntity) = Unit
    override suspend fun clearCheckpoint() = Unit
    override fun observeExcludedFolders(): Flow<List<ExcludedFolderEntity>> = flowOf(emptyList())
    override suspend fun getExcludedFolders(): List<ExcludedFolderEntity> = emptyList()
    override suspend fun upsertExcludedFolder(entity: ExcludedFolderEntity) = Unit
    override suspend fun deleteExcludedFolder(canonicalPath: String) = Unit
  }

  private class FakeEmbeddingVectorDao(
    private val rows: List<EmbeddingVectorEntity>,
  ) : EmbeddingVectorDao {
    var getAllCalls: Int = 0
    override fun observeCount(): Flow<Int> = flowOf(rows.size)
    override suspend fun countDistinctFiles(): Int = rows.map { it.canonicalPath }.distinct().size
    override suspend fun getByPath(canonicalPath: String): List<EmbeddingVectorEntity> =
      rows.filter { it.canonicalPath == canonicalPath }

    override suspend fun getByModality(modality: String): List<EmbeddingVectorEntity> =
      rows.filter { it.modality == modality }

    override suspend fun getByModalityPage(
      modality: String,
      afterPath: String,
      afterChunk: Int,
      limit: Int,
    ): List<EmbeddingVectorEntity> =
      rows.filter {
        it.modality == modality &&
          (it.canonicalPath > afterPath || (it.canonicalPath == afterPath && it.chunkIndex > afterChunk))
      }
        .sortedWith(compareBy<EmbeddingVectorEntity>({ it.canonicalPath }, { it.chunkIndex }))
        .take(limit)

    override suspend fun getByModalityPage(
      modality: String,
      afterPath: String,
      afterChunk: Int,
      limit: Int,
    ): List<EmbeddingVectorEntity> =
      rows.filter {
        it.modality == modality &&
          (it.canonicalPath > afterPath || (it.canonicalPath == afterPath && it.chunkIndex > afterChunk))
      }
        .sortedWith(compareBy<EmbeddingVectorEntity>({ it.canonicalPath }, { it.chunkIndex }))
        .take(limit)

    override suspend fun getAll(): List<EmbeddingVectorEntity> {
      getAllCalls++
      return rows
    }
    override suspend fun insertAll(entities: List<EmbeddingVectorEntity>) = Unit
    override suspend fun deleteByPathAndModality(canonicalPath: String, modality: String) = Unit
    override suspend fun deleteByPath(canonicalPath: String) = Unit
    override suspend fun deleteAll() = Unit
  }
}
