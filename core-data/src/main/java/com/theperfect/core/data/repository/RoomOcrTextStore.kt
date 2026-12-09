package com.theperfect.core.data.repository

import com.theperfect.core.data.dao.OcrTextDao
import com.theperfect.core.data.entity.OcrTextEntity
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RoomOcrTextStore(
  private val ocrTextDao: OcrTextDao,
) : OcrTextStore {

  override fun observeAllOcrRecords(): Flow<List<OcrTextRecord>> =
    ocrTextDao.observeAll().map { entities -> entities.map { it.toDomain() } }

  override suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord? =
    ocrTextDao.getByPath(canonicalPath)?.toDomain()

  override suspend fun getAllOcrRecords(): List<OcrTextRecord> =
    ocrTextDao.getAll().map { it.toDomain() }

  override suspend fun searchReadyByExtractedText(
    query: String,
    limit: Int,
    afterCanonicalPath: String,
  ): List<OcrTextRecord> {
    if (limit <= 0) return emptyList()
    return ocrTextDao.searchReadyByExtractedText(
      readyStatus = OcrReadinessState.READY.name,
      queryPattern = toSqlLikePattern(query),
      afterCanonicalPath = afterCanonicalPath,
      limit = limit,
    ).map { it.toDomain() }
  }

  override suspend fun upsertOcrRecord(record: OcrTextRecord) {
    ocrTextDao.upsert(record.toEntity())
  }

  override suspend fun deleteByCanonicalPath(canonicalPath: String) {
    ocrTextDao.deleteByPath(canonicalPath)
  }

  override suspend fun deleteAll() {
    ocrTextDao.deleteAll()
  }

  private fun OcrTextEntity.toDomain(): OcrTextRecord = OcrTextRecord(
    canonicalPath = canonicalPath,
    sourceSizeBytes = sourceSizeBytes,
    sourceLastModifiedEpochMs = sourceLastModifiedEpochMs,
    status = parseReadinessStateOrDefault(readinessStatus),
    extractedText = extractedText,
    detectedScripts = parseDetectedScripts(detectedScripts),
    pagesProcessed = pagesProcessed,
    pagesTotal = pagesTotal,
    errorCode = errorCode,
    updatedAtEpochMs = updatedAtEpochMs,
  )

  private fun OcrTextRecord.toEntity(): OcrTextEntity = OcrTextEntity(
    canonicalPath = canonicalPath,
    sourceSizeBytes = sourceSizeBytes,
    sourceLastModifiedEpochMs = sourceLastModifiedEpochMs,
    readinessStatus = status.name,
    extractedText = extractedText,
    detectedScripts = detectedScripts.map { it.name }.sorted().joinToString(","),
    pagesProcessed = pagesProcessed,
    pagesTotal = pagesTotal,
    errorCode = errorCode,
    updatedAtEpochMs = updatedAtEpochMs,
  )

  internal companion object {
    /**
     * Fallback used when a stored `readiness_status` value is unknown or corrupted.
     * [OcrReadinessState.NOT_SUPPORTED] is never treated as ready and avoids retry loops.
     */
    val DEFAULT_READINESS_STATE: OcrReadinessState = OcrReadinessState.NOT_SUPPORTED

    fun parseReadinessStateOrDefault(raw: String): OcrReadinessState =
      decodeEnumOrDefault(raw = raw, default = DEFAULT_READINESS_STATE, field = "readiness_status")

    /**
     * Parses comma-separated [OcrScript] names while safely ignoring unknown or corrupted tokens,
     * yielding an empty set when no recognized script tokens are present.
     */
    fun parseDetectedScripts(rawCsv: String): Set<OcrScript> {
      if (rawCsv.isBlank()) return emptySet()
      return rawCsv
        .split(",")
        .mapNotNull { token ->
          if (token.trim().isEmpty()) {
            null
          } else {
            decodeEnumOrNull<OcrScript>(
              raw = token,
              field = "detected_scripts",
              normalize = String::trim,
            )
          }
        }
        .toSet()
    }

    fun toSqlLikePattern(rawQuery: String): String = buildString(rawQuery.length + 2) {
      append('%')
      for (ch in rawQuery.lowercase(Locale.ROOT)) {
        if (ch == '\\' || ch == '%' || ch == '_') {
          append('\\')
        }
        append(ch)
      }
      append('%')
    }
  }
}
