package com.theperfect.core.model.search

import kotlinx.coroutines.flow.Flow

/**
 * Honest on-device OCR readiness states required by Phase S2.
 * Never reports fake readiness or unverified completion.
 */
enum class OcrReadinessState {
  PENDING,
  READY,
  FAILED,
  NOT_SUPPORTED,
}

/**
 * On-device OCR scripts supported in v1 per OD-19.
 */
enum class OcrScript {
  LATIN,
  DEVANAGARI,
}

/**
 * Persisted OCR extraction result linked to an [IndexedFileMetadata] row in the encrypted database.
 * Machine-readable [errorCode] values must never embed raw file paths or user text PII.
 */
data class OcrTextRecord(
  val canonicalPath: String,
  val sourceSizeBytes: Long,
  val sourceLastModifiedEpochMs: Long,
  val status: OcrReadinessState,
  val extractedText: String,
  val detectedScripts: Set<OcrScript>,
  val pagesProcessed: Int,
  val pagesTotal: Int,
  val errorCode: String? = null,
  val updatedAtEpochMs: Long,
) {
  init {
    require(canonicalPath.isNotBlank()) { "canonicalPath must not be blank." }
    require(sourceSizeBytes >= 0L) { "sourceSizeBytes must be non-negative." }
    require(pagesProcessed >= 0) { "pagesProcessed must be non-negative." }
    require(pagesTotal >= 0) { "pagesTotal must be non-negative." }
  }
}

/**
 * Honest aggregate OCR coverage summary across indexed files (OD-12 compliant: reports counts only,
 * with zero marketing claims about full-body or AI search).
 */
data class OcrCoverageSummary(
  val totalFiles: Int,
  val readyCount: Int,
  val pendingCount: Int,
  val failedCount: Int,
  val notSupportedCount: Int,
)

/**
 * Encrypted local database contract for storing on-device OCR outputs (Phase S2).
 */
interface OcrTextStore {
  fun observeAllOcrRecords(): Flow<List<OcrTextRecord>>

  suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord?

  suspend fun getAllOcrRecords(): List<OcrTextRecord>

  suspend fun searchReadyByExtractedText(
    query: String,
    limit: Int,
    afterCanonicalPath: String = "",
  ): List<OcrTextRecord> {
    if (limit <= 0) return emptyList()
    val needle = query.lowercase()
    return getAllOcrRecords()
      .asSequence()
      .filter {
        it.status == OcrReadinessState.READY &&
          it.canonicalPath > afterCanonicalPath &&
          it.extractedText.lowercase().contains(needle)
      }
      .sortedBy { it.canonicalPath }
      .take(limit)
      .toList()
  }

  suspend fun upsertOcrRecord(record: OcrTextRecord)

  suspend fun deleteByCanonicalPath(canonicalPath: String)

  suspend fun deleteAll()
}
