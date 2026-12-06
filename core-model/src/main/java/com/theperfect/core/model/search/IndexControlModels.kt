package com.theperfect.core.model.search

import kotlinx.coroutines.flow.Flow

/**
 * Reason why local on-device indexing is currently paused (Phase S5).
 */
enum class IndexPauseReason {
  NONE,
  USER_REQUESTED,
  LOW_BATTERY,
  THERMAL_PRESSURE,
}

/**
 * Durable lifecycle status persisted in the encrypted database for crash-safe resume (Phase S5).
 */
enum class IndexRunStatus {
  IDLE,
  RUNNING,
  PAUSED,
  COMPLETED,
  FAILED,
}

/**
 * Snapshot of local device power and thermal conditions checked during indexing (Phase S5).
 * No Android permissions are required to read battery level, charging state, or thermal status.
 */
data class DeviceIndexingConditions(
  val batteryPercent: Int,
  val isCharging: Boolean,
  val isThermalThrottled: Boolean,
) {
  init {
    require(batteryPercent in 0..100) { "batteryPercent must be in 0..100." }
  }

  fun evaluatePauseReason(
    minBatteryPercent: Int = DEFAULT_MIN_BATTERY_PERCENT,
    pauseOnThermalPressure: Boolean = true,
  ): IndexPauseReason = when {
    pauseOnThermalPressure && isThermalThrottled -> IndexPauseReason.THERMAL_PRESSURE
    !isCharging && batteryPercent < minBatteryPercent -> IndexPauseReason.LOW_BATTERY
    else -> IndexPauseReason.NONE
  }

  companion object {
    const val DEFAULT_MIN_BATTERY_PERCENT: Int = 20
  }
}

fun interface DeviceHealthProvider {
  fun currentConditions(): DeviceIndexingConditions
}

/**
 * Persisted checkpoint enabling crash-safe and pause/resume continuation across process restarts.
 */
data class IndexCheckpointRecord(
  val status: IndexRunStatus,
  val pauseReason: IndexPauseReason,
  val lastProcessedCanonicalPath: String?,
  val processedFilesCount: Int,
  val totalFilesCount: Int,
  val skippedFilesCount: Int,
  val lastErrorCode: String? = null,
  val updatedAtEpochMs: Long,
) {
  init {
    require(processedFilesCount >= 0) { "processedFilesCount must be non-negative." }
    require(totalFilesCount >= 0) { "totalFilesCount must be non-negative." }
    require(skippedFilesCount >= 0) { "skippedFilesCount must be non-negative." }
  }
}

/**
 * User-selected folder path excluded from local indexing (Phase S5).
 */
data class ExcludedFolderRecord(
  val canonicalPath: String,
  val addedAtEpochMs: Long,
) {
  init {
    require(canonicalPath.isNotBlank()) { "canonicalPath must not be blank." }
  }
}

/**
 * Encrypted local store contract for durable indexing checkpoint and user-excluded folders.
 */
interface IndexControlStore {
  fun observeCheckpoint(): Flow<IndexCheckpointRecord?>

  suspend fun getCheckpoint(): IndexCheckpointRecord?

  suspend fun saveCheckpoint(record: IndexCheckpointRecord)

  suspend fun clearCheckpoint()

  fun observeExcludedFolders(): Flow<List<ExcludedFolderRecord>>

  suspend fun getExcludedFolders(): List<ExcludedFolderRecord>

  suspend fun addExcludedFolder(record: ExcludedFolderRecord)

  suspend fun removeExcludedFolder(canonicalPath: String)
}

/**
 * Honest classification of how a search hit matched (Phase S4, OD-12 compliant).
 */
enum class SearchMatchType {
  FILENAME,
  OCR_TEXT,
  TEXT_EMBEDDING,
  IMAGE_EMBEDDING,
}

/**
 * Unified local search hit rendered in the Search UI (Phase S4).
 */
data class UnifiedSearchResultItem(
  val canonicalPath: String,
  val displayName: String,
  val mimeType: String,
  val matchType: SearchMatchType,
  val score: Float? = null,
  val matchedSnippet: String? = null,
)
