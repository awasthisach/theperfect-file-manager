package com.theperfect.core.search

import com.theperfect.core.model.search.FileInventoryEnumerator
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexedFileMetadata
import java.io.File
import java.io.IOException

data class IndexSyncSummary(
  val insertedOrUpdatedCount: Int,
  val unchangedCount: Int,
  val removedCount: Int,
  val skippedCount: Int,
  val vaultRejectedCount: Int,
)

/**
 * Phase S1 metadata inventory indexer (no ML, no network).
 *
 * - Incremental: re-writes a file row only when it is new or its size or modified timestamp changed.
 * - Vault safety: defensively refuses to persist any record whose canonical path is inside a vault root.
 * - SD card unmount resilience: only prunes missing files belonging to currently mounted volumes.
 * - One-action index wipe via [clearEntireIndex].
 */
class FileInventoryIndexer(
  private val enumerator: FileInventoryEnumerator,
  private val store: FileInventoryStore,
) {

  suspend fun syncInventory(
    policy: IndexScanPolicy,
    nowEpochMs: Long,
  ): IndexSyncSummary {
    val normalizedVaultRoots = policy.vaultRootPaths
      .mapNotNull { canonicalPathOrNull(File(it)) }
      .toSet()

    val scan = enumerator.enumerate(policy = policy, nowEpochMs = nowEpochMs)
    val existingByPath = store.getAllIndexedFiles().associateBy { it.canonicalPath }

    var upserted = 0
    var unchanged = 0
    var vaultRejected = 0
    val seenMountedPaths = hashSetOf<String>()

    for (candidate in scan.discoveredFiles) {
      val canonical = canonicalPathOrNull(File(candidate.canonicalPath)) ?: candidate.canonicalPath
      if (isUnderAnyRoot(canonical, normalizedVaultRoots)) {
        vaultRejected++
        continue
      }

      seenMountedPaths.add(canonical)
      val previous = existingByPath[canonical]
      if (previous != null &&
        previous.sizeBytes == candidate.sizeBytes &&
        previous.lastModifiedEpochMs == candidate.lastModifiedEpochMs &&
        previous.mimeType == candidate.mimeType &&
        previous.mediaType == candidate.mediaType
      ) {
        unchanged++
      } else {
        store.upsertFile(candidate.copy(canonicalPath = canonical))
        upserted++
      }
    }

    var removed = 0
    for ((existingPath, existingRecord) in existingByPath) {
      val isVaultViolation = isUnderAnyRoot(existingPath, normalizedVaultRoots)
      val missingOnMountedVolume =
        existingRecord.volumeId in scan.mountedVolumeIds && existingPath !in seenMountedPaths

      if (isVaultViolation || missingOnMountedVolume) {
        store.deleteByCanonicalPath(existingPath)
        removed++
      }
    }

    return IndexSyncSummary(
      insertedOrUpdatedCount = upserted,
      unchangedCount = unchanged,
      removedCount = removed,
      skippedCount = scan.skippedFiles.size,
      vaultRejectedCount = vaultRejected,
    )
  }

  suspend fun clearEntireIndex() {
    store.deleteAll()
  }

  private fun isUnderAnyRoot(
    candidateCanonical: String,
    roots: Set<String>,
  ): Boolean = roots.any { root ->
    val cleanRoot = root.trimEnd(File.separatorChar)
    candidateCanonical == cleanRoot || candidateCanonical.startsWith("$cleanRoot${File.separatorChar}")
  }

  private fun canonicalPathOrNull(file: File): String? =
    try {
      file.canonicalPath
    } catch (_: IOException) {
      null
    }
}
