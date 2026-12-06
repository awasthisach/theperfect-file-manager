package com.theperfect.core.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.theperfect.core.data.entity.ExcludedFolderEntity
import com.theperfect.core.data.entity.IndexCheckpointEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface IndexControlDao {
  @Query("SELECT * FROM index_control_checkpoint WHERE id = 1 LIMIT 1")
  fun observeCheckpoint(): Flow<IndexCheckpointEntity?>

  @Query("SELECT * FROM index_control_checkpoint WHERE id = 1 LIMIT 1")
  suspend fun getCheckpoint(): IndexCheckpointEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertCheckpoint(entity: IndexCheckpointEntity)

  @Query("DELETE FROM index_control_checkpoint")
  suspend fun clearCheckpoint()

  @Query("SELECT * FROM excluded_folders ORDER BY canonical_path ASC")
  fun observeExcludedFolders(): Flow<List<ExcludedFolderEntity>>

  @Query("SELECT * FROM excluded_folders ORDER BY canonical_path ASC")
  suspend fun getExcludedFolders(): List<ExcludedFolderEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertExcludedFolder(entity: ExcludedFolderEntity)

  @Query("DELETE FROM excluded_folders WHERE canonical_path = :canonicalPath")
  suspend fun deleteExcludedFolder(canonicalPath: String)
}
