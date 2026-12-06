package com.theperfect.core.model.search

import kotlinx.coroutines.flow.Flow

/**
 * Storage volume classification for local on-device indexing (Semantic Search v1, S-1).
 */
enum class StorageVolumeKind {
  INTERNAL,
  REMOVABLE_SD,
}

/**
 * Describes a local storage root (internal storage or mounted removable SD card).
 */
data class StorageVolumeDescriptor(
  val id: String,
  val rootCanonicalPath: String,
  val kind: StorageVolumeKind,
  val isMounted: Boolean,
)

/**
 * In-scope v1 file categories per docs/SEMANTIC_SEARCH_V2_PLAN.md Section 2.
 */
enum class IndexableMediaType {
  IMAGE,
  PDF,
  TEXT,
  DOCUMENT,
}

/**
 * Explicit skip reasons recorded during file inventory enumeration.
 */
enum class IndexSkipReason {
  VAULT_PATH,
  HIDDEN_OR_SYSTEM_PATH,
  EXCLUDED_FOLDER,
  EXCEEDS_SIZE_LIMIT,
  UNSUPPORTED_TYPE,
  UNREADABLE_OR_SYMLINK_ESCAPE,
  VOLUME_UNMOUNTED,
}

/**
 * Metadata-only inventory record stored in the encrypted index database (Phase S1).
 */
data class IndexedFileMetadata(
  val canonicalPath: String,
  val volumeId: String,
  val displayName: String,
  val mimeType: String,
  val mediaType: IndexableMediaType,
  val sizeBytes: Long,
  val lastModifiedEpochMs: Long,
  val indexedAtEpochMs: Long,
)

data class SkippedFileRecord(
  val path: String,
  val reason: IndexSkipReason,
)

data class InventoryEnumerationResult(
  val discoveredFiles: List<IndexedFileMetadata>,
  val skippedFiles: List<SkippedFileRecord>,
  val mountedVolumeIds: Set<String>,
)

/**
 * Policy governing file inventory enumeration and skip rules.
 * Vault paths are unconditionally excluded in v1.
 */
data class IndexScanPolicy(
  val vaultRootPaths: Set<String>,
  val excludedFolderPaths: Set<String> = emptySet(),
  val maxFileSizeBytes: Long = DEFAULT_MAX_FILE_SIZE_BYTES,
) {
  init {
    require(maxFileSizeBytes > 0L) { "maxFileSizeBytes must be positive." }
  }

  companion object {
    /** Proposed default 50 MB size cap per docs/SEMANTIC_SEARCH_V2_PLAN.md Section 3. */
    const val DEFAULT_MAX_FILE_SIZE_BYTES: Long = 50L * 1024L * 1024L
  }
}

fun interface StorageVolumeProvider {
  fun getVolumes(): List<StorageVolumeDescriptor>
}

fun interface FileInventoryEnumerator {
  fun enumerate(
    policy: IndexScanPolicy,
    nowEpochMs: Long,
  ): InventoryEnumerationResult
}

/**
 * Encrypted local store contract for indexed file metadata (Phase S1).
 */
interface FileInventoryStore {
  fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>>

  suspend fun getAllIndexedFiles(): List<IndexedFileMetadata>

  suspend fun countIndexedFiles(): Int = getAllIndexedFiles().size

  suspend fun getIndexedFilesByPaths(canonicalPaths: Collection<String>): List<IndexedFileMetadata> {
    if (canonicalPaths.isEmpty()) return emptyList()
    val pathSet = canonicalPaths.toSet()
    return getAllIndexedFiles().filter { it.canonicalPath in pathSet }
  }

  suspend fun searchByDisplayName(
    query: String,
    limit: Int,
    afterCanonicalPath: String = "",
  ): List<IndexedFileMetadata> {
    if (limit <= 0) return emptyList()
    val needle = query.lowercase()
    return getAllIndexedFiles()
      .asSequence()
      .filter { it.canonicalPath > afterCanonicalPath && it.displayName.lowercase().contains(needle) }
      .sortedBy { it.canonicalPath }
      .take(limit)
      .toList()
  }

  suspend fun upsertFile(record: IndexedFileMetadata)

  suspend fun deleteByCanonicalPath(canonicalPath: String)

  suspend fun deleteAll()
}
