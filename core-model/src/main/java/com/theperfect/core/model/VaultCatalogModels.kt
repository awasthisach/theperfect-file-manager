package com.theperfect.core.model

/**
 * Pure domain models for encrypted vault catalog records stored in Phase 1's Room + SQLCipher layer.
 */
data class VaultFolder(
  val id: String,
  val name: String,
  val parentId: String?,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
)

data class VaultItemRecord(
  val id: String,
  val folderId: String,
  val displayName: String,
  val mimeType: String,
  val sizeBytes: Long,
  val contentSha256: String,
  val storageRelativePath: String,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
  val isTrashed: Boolean = false,
  val trashedAtEpochMs: Long? = null,
)

data class VaultTag(
  val id: String,
  val name: String,
  val createdAtEpochMs: Long,
)
