package com.theperfect.core.data.repository

import com.theperfect.core.data.dao.FolderDao
import com.theperfect.core.data.dao.TagDao
import com.theperfect.core.data.dao.VaultItemDao
import com.theperfect.core.data.entity.FolderEntity
import com.theperfect.core.data.entity.ItemTagCrossRefEntity
import com.theperfect.core.data.entity.TagEntity
import com.theperfect.core.data.entity.VaultItemEntity
import com.theperfect.core.model.VaultCatalogRepository
import com.theperfect.core.model.VaultFolder
import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.VaultTag
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RoomVaultCatalogRepository(
  private val folderDao: FolderDao,
  private val vaultItemDao: VaultItemDao,
  private val tagDao: TagDao,
) : VaultCatalogRepository {

  override fun observeFolders(): Flow<List<VaultFolder>> =
    folderDao.observeAll().map { entities -> entities.map { it.toDomain() } }

  override fun observeItemsInFolder(
    folderId: String,
    includeTrashed: Boolean,
  ): Flow<List<VaultItemRecord>> =
    vaultItemDao.observeByFolder(folderId, includeTrashed).map { entities ->
      entities.map { it.toDomain() }
    }

  override fun observeTagsForItem(itemId: String): Flow<List<VaultTag>> =
    tagDao.observeTagsForItem(itemId).map { entities -> entities.map { it.toDomain() } }

  override suspend fun upsertFolder(folder: VaultFolder) {
    folderDao.upsert(folder.toEntity())
  }

  override suspend fun upsertItem(item: VaultItemRecord) {
    vaultItemDao.upsert(item.toEntity())
  }

  override suspend fun markItemTrashed(
    itemId: String,
    trashedAtEpochMs: Long,
  ) {
    vaultItemDao.markTrashed(itemId, trashedAtEpochMs)
  }

  override suspend fun upsertTag(tag: VaultTag) {
    tagDao.upsertTag(tag.toEntity())
  }

  override suspend fun attachTagToItem(
    itemId: String,
    tagId: String,
  ) {
    tagDao.attachTag(ItemTagCrossRefEntity(itemId = itemId, tagId = tagId))
  }

  override suspend fun deleteFolder(folderId: String) {
    folderDao.deleteById(folderId)
  }

  override suspend fun deleteItem(itemId: String) {
    vaultItemDao.deleteById(itemId)
  }
}

private fun FolderEntity.toDomain(): VaultFolder = VaultFolder(
  id = id,
  name = name,
  parentId = parentId,
  createdAtEpochMs = createdAtEpochMs,
  updatedAtEpochMs = updatedAtEpochMs,
)

private fun VaultFolder.toEntity(): FolderEntity = FolderEntity(
  id = id,
  name = name,
  parentId = parentId,
  createdAtEpochMs = createdAtEpochMs,
  updatedAtEpochMs = updatedAtEpochMs,
)

private fun VaultItemEntity.toDomain(): VaultItemRecord = VaultItemRecord(
  id = id,
  folderId = folderId,
  displayName = displayName,
  mimeType = mimeType,
  sizeBytes = sizeBytes,
  contentSha256 = contentSha256,
  storageRelativePath = storageRelativePath,
  createdAtEpochMs = createdAtEpochMs,
  updatedAtEpochMs = updatedAtEpochMs,
  isTrashed = isTrashed,
  trashedAtEpochMs = trashedAtEpochMs,
)

private fun VaultItemRecord.toEntity(): VaultItemEntity = VaultItemEntity(
  id = id,
  folderId = folderId,
  displayName = displayName,
  mimeType = mimeType,
  sizeBytes = sizeBytes,
  contentSha256 = contentSha256,
  storageRelativePath = storageRelativePath,
  createdAtEpochMs = createdAtEpochMs,
  updatedAtEpochMs = updatedAtEpochMs,
  isTrashed = isTrashed,
  trashedAtEpochMs = trashedAtEpochMs,
)

private fun TagEntity.toDomain(): VaultTag = VaultTag(
  id = id,
  name = name,
  createdAtEpochMs = createdAtEpochMs,
)

private fun VaultTag.toEntity(): TagEntity = TagEntity(
  id = id,
  name = name,
  createdAtEpochMs = createdAtEpochMs,
)
