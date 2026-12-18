package com.theperfect.core.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.theperfect.core.data.entity.EmbeddingVectorEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface EmbeddingVectorDao {
  @Query("SELECT COUNT(*) FROM embedding_vectors")
  fun observeCount(): Flow<Int>

  @Query("SELECT COUNT(DISTINCT canonical_path) FROM embedding_vectors")
  suspend fun countDistinctFiles(): Int

  @Query(
    """
    SELECT * FROM embedding_vectors
    WHERE canonical_path = :canonicalPath
    ORDER BY modality ASC, chunk_index ASC
    """
  )
  suspend fun getByPath(canonicalPath: String): List<EmbeddingVectorEntity>

  @Query(
    """
    SELECT * FROM embedding_vectors
    WHERE modality = :modality
    ORDER BY canonical_path ASC, chunk_index ASC
    """
  )
  suspend fun getByModality(modality: String): List<EmbeddingVectorEntity>

  @Query(
    """
    SELECT * FROM embedding_vectors
    WHERE modality = :modality
      AND (canonical_path > :afterPath OR (canonical_path = :afterPath AND chunk_index > :afterChunk))
    ORDER BY canonical_path ASC, chunk_index ASC
    LIMIT :limit
    """
  )
  suspend fun getByModalityPage(
    modality: String,
    afterPath: String,
    afterChunk: Int,
    limit: Int,
  ): List<EmbeddingVectorEntity>

  @Query("SELECT * FROM embedding_vectors ORDER BY canonical_path ASC, modality ASC, chunk_index ASC")
  suspend fun getAll(): List<EmbeddingVectorEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertAll(entities: List<EmbeddingVectorEntity>)

  @Query("DELETE FROM embedding_vectors WHERE canonical_path = :canonicalPath AND modality = :modality")
  suspend fun deleteByPathAndModality(
    canonicalPath: String,
    modality: String,
  )

  @Query("DELETE FROM embedding_vectors WHERE canonical_path = :canonicalPath")
  suspend fun deleteByPath(canonicalPath: String)

  @Query("DELETE FROM embedding_vectors")
  suspend fun deleteAll()

  @Transaction
  suspend fun replaceForFileAndModality(
    canonicalPath: String,
    modality: String,
    entities: List<EmbeddingVectorEntity>,
  ) {
    deleteByPathAndModality(canonicalPath = canonicalPath, modality = modality)
    if (entities.isNotEmpty()) {
      insertAll(entities)
    }
  }
}
