package com.theperfect.core.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "tags",
  indices = [
    Index(value = ["name"], unique = true, name = "index_tags_name"),
  ],
)
data class TagEntity(
  @PrimaryKey
  @ColumnInfo(name = "id")
  val id: String,
  @ColumnInfo(name = "name")
  val name: String,
  @ColumnInfo(name = "created_at_epoch_ms")
  val createdAtEpochMs: Long,
)

@Entity(
  tableName = "item_tag_cross_ref",
  primaryKeys = ["item_id", "tag_id"],
  foreignKeys = [
    ForeignKey(
      entity = VaultItemEntity::class,
      parentColumns = ["id"],
      childColumns = ["item_id"],
      onDelete = ForeignKey.CASCADE,
      onUpdate = ForeignKey.CASCADE,
    ),
    ForeignKey(
      entity = TagEntity::class,
      parentColumns = ["id"],
      childColumns = ["tag_id"],
      onDelete = ForeignKey.CASCADE,
      onUpdate = ForeignKey.CASCADE,
    ),
  ],
  indices = [
    Index(value = ["item_id"], name = "index_item_tag_cross_ref_item_id"),
    Index(value = ["tag_id"], name = "index_item_tag_cross_ref_tag_id"),
  ],
)
data class ItemTagCrossRefEntity(
  @ColumnInfo(name = "item_id")
  val itemId: String,
  @ColumnInfo(name = "tag_id")
  val tagId: String,
)
