package com.theperfect.core.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.theperfect.core.data.entity.FolderEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderDao {
  @Query("SELECT * FROM folders ORDER BY name ASC")
  fun observeAll(): Flow<List<FolderEntity>>

  @Query("SELECT * FROM folders WHERE id = :folderId LIMIT 1")
  suspend fun getById(folderId: String): FolderEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(folder: FolderEntity)

  @Query("DELETE FROM folders WHERE id = :folderId")
  suspend fun deleteById(folderId: String)
}
