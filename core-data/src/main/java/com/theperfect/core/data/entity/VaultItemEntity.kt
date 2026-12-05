package com.theperfect.core.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "vault_items",
  foreignKeys = [
    ForeignKey(
      entity = FolderEntity::class,
      parentColumns = ["id"],
      childColumns = ["folder_id"],
      onDelete = ForeignKey.CASCADE,
      onUpdate = ForeignKey.CASCADE,
    )
  ],
  indices = [
    Index(value = ["folder_id"], name = "index_vault_items_folder_id"),
    Index(value = ["folder_id", "is_trashed"], name = "index_vault_items_folder_id_is_trashed"),
  ],
)
data class VaultItemEntity(
  @PrimaryKey
  @ColumnInfo(name = "id")
  val id: String,
  @ColumnInfo(name = "folder_id")
  val folderId: String,
  @ColumnInfo(name = "display_name")
  val displayName: String,
  @ColumnInfo(name = "mime_type")
  val mimeType: String,
  @ColumnInfo(name = "size_bytes")
  val sizeBytes: Long,
  @ColumnInfo(name = "content_sha256")
  val contentSha256: String,
  @ColumnInfo(name = "storage_relative_path")
  val storageRelativePath: String,
  @ColumnInfo(name = "created_at_epoch_ms")
  val createdAtEpochMs: Long,
  @ColumnInfo(name = "updated_at_epoch_ms")
  val updatedAtEpochMs: Long,
  @ColumnInfo(name = "is_trashed", defaultValue = "0")
  val isTrashed: Boolean = false,
  @ColumnInfo(name = "trashed_at_epoch_ms", defaultValue = "NULL")
  val trashedAtEpochMs: Long? = null,
)
