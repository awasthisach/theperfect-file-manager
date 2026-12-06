package com.theperfect.core.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Singleton Room v6 entity persisting local indexing progress and pause state inside the
 * encrypted database so indexing can resume safely after pause, battery/thermal halt, or crash.
 */
@Entity(tableName = "index_control_checkpoint")
data class IndexCheckpointEntity(
  @PrimaryKey
  @ColumnInfo(name = "id")
  val id: Int = SINGLETON_ID,
  @ColumnInfo(name = "status")
  val status: String,
  @ColumnInfo(name = "pause_reason")
  val pauseReason: String,
  @ColumnInfo(name = "last_processed_canonical_path")
  val lastProcessedCanonicalPath: String?,
  @ColumnInfo(name = "processed_files_count")
  val processedFilesCount: Int,
  @ColumnInfo(name = "total_files_count")
  val totalFilesCount: Int,
  @ColumnInfo(name = "skipped_files_count")
  val skippedFilesCount: Int,
  @ColumnInfo(name = "last_error_code")
  val lastErrorCode: String?,
  @ColumnInfo(name = "updated_at_epoch_ms")
  val updatedAtEpochMs: Long,
) {
  companion object {
    const val SINGLETON_ID: Int = 1
  }
}

/**
 * Room v6 entity persisting user-excluded folder paths inside the encrypted database.
 */
@Entity(tableName = "excluded_folders")
data class ExcludedFolderEntity(
  @PrimaryKey
  @ColumnInfo(name = "canonical_path")
  val canonicalPath: String,
  @ColumnInfo(name = "added_at_epoch_ms")
  val addedAtEpochMs: Long,
)
