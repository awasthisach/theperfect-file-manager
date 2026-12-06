package com.theperfect.core.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "ocr_text_entries",
  foreignKeys = [
    ForeignKey(
      entity = IndexedFileEntity::class,
      parentColumns = ["canonical_path"],
      childColumns = ["canonical_path"],
      onDelete = ForeignKey.CASCADE,
      onUpdate = ForeignKey.CASCADE,
    ),
  ],
  indices = [
    Index(value = ["readiness_status"]),
    Index(value = ["updated_at_epoch_ms"]),
  ],
)
data class OcrTextEntity(
  @PrimaryKey
  @ColumnInfo(name = "canonical_path")
  val canonicalPath: String,
  @ColumnInfo(name = "source_size_bytes")
  val sourceSizeBytes: Long,
  @ColumnInfo(name = "source_last_modified_epoch_ms")
  val sourceLastModifiedEpochMs: Long,
  @ColumnInfo(name = "readiness_status")
  val readinessStatus: String,
  @ColumnInfo(name = "extracted_text")
  val extractedText: String,
  @ColumnInfo(name = "detected_scripts")
  val detectedScripts: String,
  @ColumnInfo(name = "pages_processed")
  val pagesProcessed: Int,
  @ColumnInfo(name = "pages_total")
  val pagesTotal: Int,
  @ColumnInfo(name = "error_code")
  val errorCode: String?,
  @ColumnInfo(name = "updated_at_epoch_ms")
  val updatedAtEpochMs: Long,
)
