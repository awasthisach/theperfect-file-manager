package com.theperfect.core.data.repository

import com.theperfect.core.data.dao.EmbeddingVectorDao
import com.theperfect.core.data.entity.EmbeddingVectorEntity
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingVectorRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RoomEmbeddingIndexStorePagingTest {
  @Test
  fun forEachEmbeddingByModality_visitsEveryRowOnceInOrderAcrossPages() = runBlocking {
    val expected = mutableListOf<Pair<String, Int>>()
    val rows = mutableListOf<EmbeddingVectorEntity>()
    for (file in 0 until 150) {
      val path = "/files/f%03d.txt".format(file)
      for (chunk in 0 until 5) {
        rows.add(entity(path, chunk, "TEXT"))
        expected.add(path to chunk)
      }
    }
    rows.add(entity("/files/image.png", 0, "IMAGE"))

    val store = RoomEmbeddingIndexStore(PagingFakeDao(rows.shuffled(java.util.Random(7))))
    val visited = mutableListOf<Pair<String, Int>>()
    store.forEachEmbeddingByModality(EmbeddingModality.TEXT) { record: EmbeddingVectorRecord ->
      visited.add(record.canonicalPath to record.chunkIndex)
    }

    assertEquals(expected, visited)
  }

  private fun entity(path: String, chunk: Int, modality: String) = EmbeddingVectorEntity(
    canonicalPath = path,
    chunkIndex = chunk,
    modality = modality,
    modelId = "test-model",
    vectorDimension = 3,
    vectorBlob = FloatVectorBlobCodec.encode(floatArrayOf(1f, 0f, 0f)),
    sourceSizeBytes = 1L,
    sourceLastModifiedEpochMs = 1L,
    updatedAtEpochMs = 1L,
  )
}

/** Emulates the SQL of [EmbeddingVectorDao] closely enough to exercise keyset paging. */
private class PagingFakeDao(private val rows: List<EmbeddingVectorEntity>) : EmbeddingVectorDao {
  override fun observeCount(): Flow<Int> = flowOf(rows.size)

  override suspend fun countDistinctFiles(): Int = rows.map { it.canonicalPath }.distinct().size

  override suspend fun getByPath(canonicalPath: String): List<EmbeddingVectorEntity> =
    rows.filter { it.canonicalPath == canonicalPath }

  override suspend fun getByModality(modality: String): List<EmbeddingVectorEntity> =
    rows.filter { it.modality == modality }
      .sortedWith(compareBy<EmbeddingVectorEntity>({ it.canonicalPath }, { it.chunkIndex }))

  override suspend fun getByModalityPage(
    modality: String,
    afterPath: String,
    afterChunk: Int,
    limit: Int,
  ): List<EmbeddingVectorEntity> =
    getByModality(modality)
      .filter { it.canonicalPath > afterPath || (it.canonicalPath == afterPath && it.chunkIndex > afterChunk) }
      .take(limit)

  override suspend fun getAll(): List<EmbeddingVectorEntity> = rows

  override suspend fun insertAll(entities: List<EmbeddingVectorEntity>) {
    error("not used in this test")
  }

  override suspend fun deleteByPathAndModality(canonicalPath: String, modality: String) {
    error("not used in this test")
  }

  override suspend fun deleteByPath(canonicalPath: String) {
    error("not used in this test")
  }

  override suspend fun deleteAll() {
    error("not used in this test")
  }
}
