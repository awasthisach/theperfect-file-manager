package com.theperfect.core.search

import com.theperfect.core.model.search.DeviceHealthProvider
import com.theperfect.core.model.search.DeviceIndexingConditions
import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.ExcludedFolderRecord
import com.theperfect.core.model.search.FileInventoryEnumerator
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexCheckpointRecord
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.IndexPauseReason
import com.theperfect.core.model.search.IndexRunStatus
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrTextStore
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class ResumableIndexRunResult(
  val status: IndexRunStatus,
  val pauseReason: IndexPauseReason,
  val insertedOrUpdatedCount: Int,
  val unchangedCount: Int,
  val removedCount: Int,
  val skippedCount: Int,
  val vaultRejectedCount: Int,
  val resumedFromPath: String?,
  val processedFilesCount: Int,
  val totalFilesCount: Int,
)

/**
 * Phase S5 resumable, incremental local index controller.
 *
 * Guarantees:
 * - Incremental: re-processes a file only when it is new or its size / lastModifiedEpochMs / MIME changed.
 * - Pause & resume: halts cleanly on user pause, low battery (< [minBatteryPercent] while discharging),
 *   or thermal throttling, saving durable progress to [IndexControlStore].
 * - Crash-safe resume: persists a checkpoint after every committed file so a crash or restart skips
 *   already-committed unchanged prefix files while still processing any new or modified files before
 *   `lastProcessedCanonicalPath`.
 * - Folder exclusions: merges user-excluded folders into [IndexScanPolicy] and purges excluded entries.
 * - Vault safety: unconditionally rejects vault roots and `the_perfect_vault.db*`.
 * - One-action index wipe: [deleteEntireIndex] clears inventory (cascading in SQLite), OCR records,
 *   embeddings, and durable checkpoint.
 */
class ResumableIndexController(
  private val enumerator: FileInventoryEnumerator,
  private val fileInventoryStore: FileInventoryStore,
  private val ocrTextStore: OcrTextStore,
  private val embeddingIndexStore: EmbeddingIndexStore,
  private val indexControlStore: IndexControlStore,
  private val deviceHealthProvider: DeviceHealthProvider = DeviceHealthProvider {
    DeviceIndexingConditions(batteryPercent = 100, isCharging = true, isThermalThrottled = false)
  },
  private val minBatteryPercent: Int = DeviceIndexingConditions.DEFAULT_MIN_BATTERY_PERCENT,
  private val pauseOnThermalPressure: Boolean = true,
  private val onFileIndexed: suspend (IndexedFileMetadata) -> Unit = {},
  private val beforeFileCommitHook: (IndexedFileMetadata) -> Unit = {},
) {
  private val userPauseRequested = AtomicBoolean(false)
  private val indexMutationMutex = Mutex()
  private val activeRunCheckpointPersisted = AtomicBoolean(false)
  private val indexMutationGeneration = AtomicLong(0L)

  fun requestPause() {
    userPauseRequested.set(true)
  }

  fun clearPauseRequest() {
    userPauseRequested.set(false)
  }

  suspend fun addExcludedFolder(
    folderPath: String,
    nowEpochMs: Long,
  ): Unit {
    indexMutationGeneration.incrementAndGet()
    withContext(Dispatchers.IO) {
      indexMutationMutex.withLock {
        val canonical = canonicalPathOrNull(File(folderPath)) ?: folderPath.trim()
        require(canonical.isNotBlank()) { "Excluded folder path must not be blank." }
        indexControlStore.addExcludedFolder(
          ExcludedFolderRecord(
            canonicalPath = canonical,
            addedAtEpochMs = nowEpochMs,
          )
        )
        // Once the exclusion is persisted, finish its purge even if the caller is cancelled.
        // Otherwise excluded records could remain searchable until a manual retry.
        withContext(NonCancellable) {
          val existing = fileInventoryStore.getAllIndexedFiles()
          for (record in existing) {
            if (isUnderRoot(record.canonicalPath, canonical)) {
              embeddingIndexStore.deleteByCanonicalPath(record.canonicalPath)
              ocrTextStore.deleteByCanonicalPath(record.canonicalPath)
              fileInventoryStore.deleteByCanonicalPath(record.canonicalPath)
            }
          }
        }
      }
    }
  }

  suspend fun removeExcludedFolder(folderPath: String) {
    indexMutationGeneration.incrementAndGet()
    withContext(Dispatchers.IO) {
      indexMutationMutex.withLock {
        val canonical = canonicalPathOrNull(File(folderPath)) ?: folderPath.trim()
        indexControlStore.removeExcludedFolder(canonical)
      }
    }
  }

  suspend fun getExcludedFolders(): List<ExcludedFolderRecord> =
    indexControlStore.getExcludedFolders()

  suspend fun getCheckpoint(): IndexCheckpointRecord? =
    indexControlStore.getCheckpoint()

  /**
   * One-action complete index wipe (Phase S5 + Plan Section 4 & 8).
   * In SQLite with foreign keys enabled, deleting `indexed_files` cascades to `ocr_text_entries`
   * and `embedding_vectors`; explicit clears also ensure cleanup across fake/in-memory stores.
   * Across multiple stores this cleanup is retry-safe and idempotent rather than atomic: if
   * cancelled mid-sequence, the checkpoint remains until a subsequent call completes the wipe.
   */
  suspend fun deleteEntireIndex() {
    indexMutationGeneration.incrementAndGet()
    withContext(Dispatchers.IO) {
      indexMutationMutex.withLock {
        userPauseRequested.set(false)
        fileInventoryStore.deleteAll()
        currentCoroutineContext().ensureActive()
        ocrTextStore.deleteAll()
        currentCoroutineContext().ensureActive()
        embeddingIndexStore.deleteAll()
        currentCoroutineContext().ensureActive()
        indexControlStore.clearCheckpoint()
      }
    }
  }

  /**
   * Runs or resumes incremental indexing under [basePolicy] on [Dispatchers.IO] so blocking
   * directory enumeration and filesystem syscalls never execute on the caller's dispatcher.
   */
  suspend fun runOrResume(
    basePolicy: IndexScanPolicy,
    nowEpochMs: Long,
  ): ResumableIndexRunResult {
    val requestedMutationGeneration = indexMutationGeneration.get()
    return withContext(Dispatchers.IO) {
      indexMutationMutex.withLock {
        if (indexMutationGeneration.get() != requestedMutationGeneration) {
          throw CancellationException("Index state changed before indexing started.")
        }
        activeRunCheckpointPersisted.set(false)
        try {
          runOrResumeOnCurrentDispatcher(basePolicy = basePolicy, nowEpochMs = nowEpochMs)
      } catch (cancelled: CancellationException) {
        if (activeRunCheckpointPersisted.get()) withContext(NonCancellable) {
          indexControlStore.getCheckpoint()?.takeIf { it.status == IndexRunStatus.RUNNING }?.let { checkpoint ->
            indexControlStore.saveCheckpoint(
              checkpoint.copy(
                status = IndexRunStatus.PAUSED,
                pauseReason = IndexPauseReason.USER_REQUESTED,
                updatedAtEpochMs = nowEpochMs,
              )
            )
          }
        }
          throw cancelled
        }
      }
    }
  }

  private suspend fun runOrResumeOnCurrentDispatcher(
    basePolicy: IndexScanPolicy,
    nowEpochMs: Long,
  ): ResumableIndexRunResult {
    val persistedExcluded = indexControlStore.getExcludedFolders().map { it.canonicalPath }.toSet()
    val effectivePolicy = basePolicy.copy(
      excludedFolderPaths = basePolicy.excludedFolderPaths + persistedExcluded,
    )

    val normalizedVaultRoots = effectivePolicy.vaultRootPaths
      .mapNotNull { canonicalPathOrNull(File(it)) }
      .toSet()
    val normalizedExcludedRoots = effectivePolicy.excludedFolderPaths
      .mapNotNull { canonicalPathOrNull(File(it)) }
      .toSet()

    val priorCheckpoint = indexControlStore.getCheckpoint()
    val resumeAfterPath = priorCheckpoint
      ?.takeIf { it.status == IndexRunStatus.PAUSED || it.status == IndexRunStatus.RUNNING }
      ?.lastProcessedCanonicalPath

    val scan = enumerator.enumerate(policy = effectivePolicy, nowEpochMs = nowEpochMs)
    val sortedCandidates = scan.discoveredFiles
      .map { candidate ->
        val canonical = canonicalPathOrNull(File(candidate.canonicalPath)) ?: candidate.canonicalPath
        candidate.copy(canonicalPath = canonical)
      }
      .sortedBy { it.canonicalPath }
    val totalCount = sortedCandidates.size
    val existingByPath = fileInventoryStore.getAllIndexedFiles().associateBy { record ->
      canonicalPathOrNull(File(record.canonicalPath)) ?: record.canonicalPath
    }

    var insertedOrUpdated = 0
    var unchanged = 0
    var vaultRejected = 0
    var processedCount = 0
    var lastCommittedPath = resumeAfterPath
    val seenMountedPaths = hashSetOf<String>()

    // Pre-check health/pause before starting work.
    val initialPause = evaluatePauseReason()
    if (initialPause != IndexPauseReason.NONE) {
      indexControlStore.saveCheckpoint(
        IndexCheckpointRecord(
          status = IndexRunStatus.PAUSED,
          pauseReason = initialPause,
          lastProcessedCanonicalPath = lastCommittedPath,
          processedFilesCount = priorCheckpoint?.processedFilesCount?.coerceAtMost(totalCount) ?: 0,
          totalFilesCount = totalCount,
          skippedFilesCount = scan.skippedFiles.size,
          updatedAtEpochMs = nowEpochMs,
        )
      )
      return ResumableIndexRunResult(
        status = IndexRunStatus.PAUSED,
        pauseReason = initialPause,
        insertedOrUpdatedCount = 0,
        unchangedCount = 0,
        removedCount = 0,
        skippedCount = scan.skippedFiles.size,
        vaultRejectedCount = 0,
        resumedFromPath = resumeAfterPath,
        processedFilesCount = priorCheckpoint?.processedFilesCount?.coerceAtMost(totalCount) ?: 0,
        totalFilesCount = totalCount,
      )
    }

    // Persist RUNNING checkpoint before entering file loop so an abrupt crash is detectable.
    activeRunCheckpointPersisted.set(true)
    indexControlStore.saveCheckpoint(
      IndexCheckpointRecord(
        status = IndexRunStatus.RUNNING,
        pauseReason = IndexPauseReason.NONE,
        lastProcessedCanonicalPath = lastCommittedPath,
        processedFilesCount = 0,
        totalFilesCount = totalCount,
        skippedFilesCount = scan.skippedFiles.size,
        updatedAtEpochMs = nowEpochMs,
      )
    )

    for (candidate in sortedCandidates) {
      val canonical = candidate.canonicalPath
      if (SemanticEmbeddingIndexer.isVaultOrDatabasePath(canonical, normalizedVaultRoots)) {
        vaultRejected++
        continue
      }
      if (normalizedExcludedRoots.any { isUnderRoot(canonical, it) }) {
        continue
      }

      seenMountedPaths.add(canonical)

      val previous = existingByPath[canonical]
      val isUnchanged = previous != null &&
        previous.sizeBytes == candidate.sizeBytes &&
        previous.lastModifiedEpochMs == candidate.lastModifiedEpochMs &&
        previous.mimeType == candidate.mimeType &&
        previous.mediaType == candidate.mediaType

      // Skip already-committed unchanged prefix entries when resuming from a pause or crash checkpoint.
      // New or modified files alphabetically before the checkpoint must still be processed.
      if (resumeAfterPath != null && canonical <= resumeAfterPath && isUnchanged) {
        processedCount++
        unchanged++
        continue
      }

      val pauseReason = evaluatePauseReason()
      if (pauseReason != IndexPauseReason.NONE) {
        indexControlStore.saveCheckpoint(
          IndexCheckpointRecord(
            status = IndexRunStatus.PAUSED,
            pauseReason = pauseReason,
            lastProcessedCanonicalPath = lastCommittedPath,
            processedFilesCount = processedCount,
            totalFilesCount = totalCount,
            skippedFilesCount = scan.skippedFiles.size,
            updatedAtEpochMs = nowEpochMs,
          )
        )
        return ResumableIndexRunResult(
          status = IndexRunStatus.PAUSED,
          pauseReason = pauseReason,
          insertedOrUpdatedCount = insertedOrUpdated,
          unchangedCount = unchanged,
          removedCount = 0,
          skippedCount = scan.skippedFiles.size,
          vaultRejectedCount = vaultRejected,
          resumedFromPath = resumeAfterPath,
          processedFilesCount = processedCount,
          totalFilesCount = totalCount,
        )
      }

      beforeFileCommitHook(candidate)

      if (isUnchanged) {
        unchanged++
      } else {
        fileInventoryStore.upsertFile(candidate)
        onFileIndexed(candidate)
        insertedOrUpdated++
      }

      processedCount++
      if (lastCommittedPath == null || canonical > lastCommittedPath) {
        lastCommittedPath = canonical
      }

      // Persist durable checkpoint after every committed file so crash-recovery never loses progress.
      indexControlStore.saveCheckpoint(
        IndexCheckpointRecord(
          status = IndexRunStatus.RUNNING,
          pauseReason = IndexPauseReason.NONE,
          lastProcessedCanonicalPath = lastCommittedPath,
          processedFilesCount = processedCount,
          totalFilesCount = totalCount,
          skippedFilesCount = scan.skippedFiles.size,
          updatedAtEpochMs = nowEpochMs,
        )
      )
    }

    // Prune deleted files on currently mounted volumes, plus any vault or excluded-folder violations.
    var removed = 0
    for ((existingPath, existingRecord) in existingByPath) {
      val existingCanonical = canonicalPathOrNull(File(existingPath)) ?: existingPath
      val isVaultViolation =
        SemanticEmbeddingIndexer.isVaultOrDatabasePath(existingCanonical, normalizedVaultRoots)
      val isExcluded = normalizedExcludedRoots.any { isUnderRoot(existingCanonical, it) }
      val missingOnMountedVolume =
        existingRecord.volumeId in scan.mountedVolumeIds && existingCanonical !in seenMountedPaths

      if (isVaultViolation || isExcluded || missingOnMountedVolume) {
        val storedPath = existingRecord.canonicalPath
        embeddingIndexStore.deleteByCanonicalPath(storedPath)
        ocrTextStore.deleteByCanonicalPath(storedPath)
        fileInventoryStore.deleteByCanonicalPath(storedPath)
        removed++
      }
    }

    indexControlStore.saveCheckpoint(
      IndexCheckpointRecord(
        status = IndexRunStatus.COMPLETED,
        pauseReason = IndexPauseReason.NONE,
        lastProcessedCanonicalPath = null,
        processedFilesCount = processedCount,
        totalFilesCount = totalCount,
        skippedFilesCount = scan.skippedFiles.size,
        updatedAtEpochMs = nowEpochMs,
      )
    )

    return ResumableIndexRunResult(
      status = IndexRunStatus.COMPLETED,
      pauseReason = IndexPauseReason.NONE,
      insertedOrUpdatedCount = insertedOrUpdated,
      unchangedCount = unchanged,
      removedCount = removed,
      skippedCount = scan.skippedFiles.size,
      vaultRejectedCount = vaultRejected,
      resumedFromPath = resumeAfterPath,
      processedFilesCount = processedCount,
      totalFilesCount = totalCount,
    )
  }

  private fun evaluatePauseReason(): IndexPauseReason {
    if (userPauseRequested.get()) return IndexPauseReason.USER_REQUESTED
    return deviceHealthProvider
      .currentConditions()
      .evaluatePauseReason(
        minBatteryPercent = minBatteryPercent,
        pauseOnThermalPressure = pauseOnThermalPressure,
      )
  }

  private fun isUnderRoot(
    candidateCanonical: String,
    rootCanonical: String,
  ): Boolean {
    val cleanRoot = rootCanonical.trimEnd(File.separatorChar)
    return candidateCanonical == cleanRoot ||
      candidateCanonical.startsWith("$cleanRoot${File.separatorChar}")
  }

  private fun canonicalPathOrNull(file: File): String? =
    try {
      file.canonicalPath
    } catch (_: IOException) {
      null
    }
}
