package com.theperfect.core.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "indexed_files",
  indices = [
    Index(value = ["volume_id"]),
    Index(value = ["media_type"]),
    Index(value = ["last_modified_epoch_ms"]),
  ],
)
data class IndexedFileEntity(
  @PrimaryKey
  @ColumnInfo(name = "canonical_path")
  val canonicalPath: String,
  @ColumnInfo(name = "volume_id")
  val volumeId: String,
  @ColumnInfo(name = "display_name")
  val displayName: String,
  @ColumnInfo(name = "mime_type")
  val mimeType: String,
  @ColumnInfo(name = "media_type")
  val mediaType: String,
  @ColumnInfo(name = "size_bytes")
  val sizeBytes: Long,
  @ColumnInfo(name = "last_modified_epoch_ms")
  val lastModifiedEpochMs: Long,
  @ColumnInfo(name = "indexed_at_epoch_ms")
  val indexedAtEpochMs: Long,
)
