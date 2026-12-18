package com.theperfect.core.data.repository

import com.theperfect.core.data.dao.EmbeddingVectorDao
import com.theperfect.core.data.entity.EmbeddingVectorEntity
import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingVectorRecord
import kotlinx.coroutines.flow.Flow

class RoomEmbeddingIndexStore(
  private val embeddingVectorDao: EmbeddingVectorDao,
) : EmbeddingIndexStore {

  override fun observeEmbeddingCount(): Flow<Int> = embeddingVectorDao.observeCount()

  override suspend fun getEmbeddingsForFile(canonicalPath: String): List<EmbeddingVectorRecord> =
    embeddingVectorDao.getByPath(canonicalPath).map { it.toDomain() }

  override suspend fun getEmbeddingsByModality(modality: EmbeddingModality): List<EmbeddingVectorRecord> =
    embeddingVectorDao.getByModality(modality.name).map { it.toDomain() }

  override suspend fun getAllEmbeddings(): List<EmbeddingVectorRecord> =
    embeddingVectorDao.getAll().map { it.toDomain() }

  override suspend fun forEachEmbeddingByModality(
    modality: EmbeddingModality,
    visit: (EmbeddingVectorRecord) -> Unit,
  ) {
    var afterPath = ""
    var afterChunk = -1
    while (true) {
      val page = embeddingVectorDao.getByModalityPage(
        modality = modality.name,
        afterPath = afterPath,
        afterChunk = afterChunk,
        limit = PAGE_SIZE,
      )
      for (entity in page) {
        visit(entity.toDomain())
      }
      if (page.size < PAGE_SIZE) break
      val last = page.last()
      afterPath = last.canonicalPath
      afterChunk = last.chunkIndex
    }
  }

  override suspend fun countEmbeddedFiles(): Int = embeddingVectorDao.countDistinctFiles()

  override suspend fun replaceEmbeddingsForFile(
    canonicalPath: String,
    modality: EmbeddingModality,
    records: List<EmbeddingVectorRecord>,
  ) {
    for (record in records) {
      require(record.canonicalPath == canonicalPath) {
        "All replacement records must match canonicalPath."
      }
      require(record.modality == modality) {
        "All replacement records must match modality $modality."
      }
    }
    embeddingVectorDao.replaceForFileAndModality(
      canonicalPath = canonicalPath,
      modality = modality.name,
      entities = records.map { it.toEntity() },
    )
  }

  override suspend fun deleteByCanonicalPath(canonicalPath: String) {
    embeddingVectorDao.deleteByPath(canonicalPath)
  }

  override suspend fun deleteAll() {
    embeddingVectorDao.deleteAll()
  }

  private fun EmbeddingVectorEntity.toDomain(): EmbeddingVectorRecord = EmbeddingVectorRecord(
    canonicalPath = canonicalPath,
    chunkIndex = chunkIndex,
    modality = parseModalityOrDefault(modality),
    modelId = modelId,
    vector = FloatVectorBlobCodec.decode(vectorBlob, vectorDimension),
    sourceSizeBytes = sourceSizeBytes,
    sourceLastModifiedEpochMs = sourceLastModifiedEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
  )

  private fun EmbeddingVectorRecord.toEntity(): EmbeddingVectorEntity = EmbeddingVectorEntity(
    canonicalPath = canonicalPath,
    chunkIndex = chunkIndex,
    modality = modality.name,
    modelId = modelId,
    vectorDimension = vector.size,
    vectorBlob = FloatVectorBlobCodec.encode(vector),
    sourceSizeBytes = sourceSizeBytes,
    sourceLastModifiedEpochMs = sourceLastModifiedEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
  )

  internal companion object {
    /**
     * Fallback used when a stored `modality` value is unknown or corrupted.
     * [EmbeddingModality.TEXT] avoids misclassifying an unrecognized vector as an image embedding.
     */
    val DEFAULT_MODALITY: EmbeddingModality = EmbeddingModality.TEXT

    /** Rows read per page when streaming embeddings, which keeps memory bounded. */
    const val PAGE_SIZE: Int = 256

    fun parseModalityOrDefault(raw: String): EmbeddingModality =
      decodeEnumOrDefault(raw = raw, default = DEFAULT_MODALITY, field = "modality")
  }
}
