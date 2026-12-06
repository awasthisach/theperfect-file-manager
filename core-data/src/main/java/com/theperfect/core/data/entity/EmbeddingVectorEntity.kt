package com.theperfect.core.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * Room v5 entity storing normalized on-device embedding vectors as IEEE-754 BLOBs inside the
 * encrypted SQLCipher database.
 *
 * Linked to [IndexedFileEntity] with ON DELETE CASCADE so deleting a file or wiping the index
 * automatically removes every associated embedding chunk.
 */
@Entity(
  tableName = "embedding_vectors",
  primaryKeys = ["canonical_path", "chunk_index", "modality"],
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
    Index(value = ["canonical_path"]),
    Index(value = ["modality", "model_id"]),
    Index(value = ["updated_at_epoch_ms"]),
  ],
)
data class EmbeddingVectorEntity(
  @ColumnInfo(name = "canonical_path")
  val canonicalPath: String,
  @ColumnInfo(name = "chunk_index")
  val chunkIndex: Int,
  @ColumnInfo(name = "modality")
  val modality: String,
  @ColumnInfo(name = "model_id")
  val modelId: String,
  @ColumnInfo(name = "vector_dimension")
  val vectorDimension: Int,
  @ColumnInfo(name = "vector_blob", typeAffinity = ColumnInfo.BLOB)
  val vectorBlob: ByteArray,
  @ColumnInfo(name = "source_size_bytes")
  val sourceSizeBytes: Long,
  @ColumnInfo(name = "source_last_modified_epoch_ms")
  val sourceLastModifiedEpochMs: Long,
  @ColumnInfo(name = "updated_at_epoch_ms")
  val updatedAtEpochMs: Long,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is EmbeddingVectorEntity) return false
    return canonicalPath == other.canonicalPath &&
      chunkIndex == other.chunkIndex &&
      modality == other.modality &&
      modelId == other.modelId &&
      vectorDimension == other.vectorDimension &&
      vectorBlob.contentEquals(other.vectorBlob) &&
      sourceSizeBytes == other.sourceSizeBytes &&
      sourceLastModifiedEpochMs == other.sourceLastModifiedEpochMs &&
      updatedAtEpochMs == other.updatedAtEpochMs
  }

  override fun hashCode(): Int {
    var result = canonicalPath.hashCode()
    result = 31 * result + chunkIndex
    result = 31 * result + modality.hashCode()
    result = 31 * result + modelId.hashCode()
    result = 31 * result + vectorDimension
    result = 31 * result + vectorBlob.contentHashCode()
    result = 31 * result + sourceSizeBytes.hashCode()
    result = 31 * result + sourceLastModifiedEpochMs.hashCode()
    result = 31 * result + updatedAtEpochMs.hashCode()
    return result
  }
}
