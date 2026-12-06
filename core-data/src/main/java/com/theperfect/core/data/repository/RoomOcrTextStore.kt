package com.theperfect.core.data.repository

import com.theperfect.core.data.dao.OcrTextDao
import com.theperfect.core.data.entity.OcrTextEntity
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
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
    status = OcrReadinessState.valueOf(readinessStatus),
    extractedText = extractedText,
    detectedScripts = if (detectedScripts.isBlank()) {
      emptySet()
    } else {
      detectedScripts
        .split(",")
        .mapNotNull { token -> token.trim().takeIf { it.isNotEmpty() }?.let(OcrScript::valueOf) }
        .toSet()
    },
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
}
