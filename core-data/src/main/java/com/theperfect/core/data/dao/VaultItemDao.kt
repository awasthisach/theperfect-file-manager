package com.theperfect.core.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.theperfect.core.data.entity.VaultItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface VaultItemDao {
  @Query(
    """
    SELECT * FROM vault_items
    WHERE folder_id = :folderId AND (:includeTrashed = 1 OR is_trashed = 0)
    ORDER BY updated_at_epoch_ms DESC
    """
  )
  fun observeByFolder(
    folderId: String,
    includeTrashed: Boolean,
  ): Flow<List<VaultItemEntity>>

  @Query("SELECT * FROM vault_items WHERE id = :itemId LIMIT 1")
  suspend fun getById(itemId: String): VaultItemEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(item: VaultItemEntity)

  @Query(
    """
    UPDATE vault_items
    SET is_trashed = 1, trashed_at_epoch_ms = :trashedAtEpochMs, updated_at_epoch_ms = :trashedAtEpochMs
    WHERE id = :itemId
    """
  )
  suspend fun markTrashed(
    itemId: String,
    trashedAtEpochMs: Long,
  )

  @Query("DELETE FROM vault_items WHERE id = :itemId")
  suspend fun deleteById(itemId: String)
}
