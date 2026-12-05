package com.theperfect.core.model

import kotlinx.coroutines.flow.Flow

/**
 * Repository contract abstracting encrypted database access from feature and UI layers.
 */
interface VaultCatalogRepository {
  fun observeFolders(): Flow<List<VaultFolder>>

  fun observeItemsInFolder(
    folderId: String,
    includeTrashed: Boolean = false,
  ): Flow<List<VaultItemRecord>>

  fun observeTagsForItem(itemId: String): Flow<List<VaultTag>>

  suspend fun upsertFolder(folder: VaultFolder)

  suspend fun upsertItem(item: VaultItemRecord)

  suspend fun markItemTrashed(
    itemId: String,
    trashedAtEpochMs: Long,
  )

  suspend fun upsertTag(tag: VaultTag)

  suspend fun attachTagToItem(
    itemId: String,
    tagId: String,
  )

  suspend fun deleteFolder(folderId: String)

  suspend fun deleteItem(itemId: String)
}
