package com.theperfect.core.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.theperfect.core.data.entity.IndexedFileEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface IndexedFileDao {
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(entity: IndexedFileEntity)

  @Query("SELECT * FROM indexed_files ORDER BY canonical_path ASC")
  fun observeAll(): Flow<List<IndexedFileEntity>>

  @Query("SELECT * FROM indexed_files ORDER BY canonical_path ASC")
  suspend fun getAll(): List<IndexedFileEntity>

  @Query("DELETE FROM indexed_files WHERE canonical_path = :canonicalPath")
  suspend fun deleteByPath(canonicalPath: String)

  @Query("DELETE FROM indexed_files")
  suspend fun deleteAll()
}
