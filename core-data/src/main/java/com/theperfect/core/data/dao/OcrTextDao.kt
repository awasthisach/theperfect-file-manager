package com.theperfect.core.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.theperfect.core.data.entity.OcrTextEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface OcrTextDao {
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(entity: OcrTextEntity)

  @Query("SELECT * FROM ocr_text_entries ORDER BY canonical_path ASC")
  fun observeAll(): Flow<List<OcrTextEntity>>

  @Query("SELECT * FROM ocr_text_entries WHERE canonical_path = :canonicalPath LIMIT 1")
  suspend fun getByPath(canonicalPath: String): OcrTextEntity?

  @Query("SELECT * FROM ocr_text_entries ORDER BY canonical_path ASC")
  suspend fun getAll(): List<OcrTextEntity>

  @Query(
    """
    SELECT * FROM ocr_text_entries
    WHERE readiness_status = :readyStatus
      AND LOWER(extracted_text) LIKE :queryPattern ESCAPE '\'
      AND canonical_path > :afterCanonicalPath
    ORDER BY canonical_path ASC
    LIMIT :limit
    """
  )
  suspend fun searchReadyByExtractedText(
    readyStatus: String,
    queryPattern: String,
    afterCanonicalPath: String,
    limit: Int,
  ): List<OcrTextEntity>

  @Query("DELETE FROM ocr_text_entries WHERE canonical_path = :canonicalPath")
  suspend fun deleteByPath(canonicalPath: String)

  @Query("DELETE FROM ocr_text_entries")
  suspend fun deleteAll()
}
