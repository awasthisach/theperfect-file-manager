package com.theperfect.core.data.repository

import com.theperfect.core.data.dao.IndexControlDao
import com.theperfect.core.data.entity.ExcludedFolderEntity
import com.theperfect.core.data.entity.IndexCheckpointEntity
import com.theperfect.core.model.search.ExcludedFolderRecord
import com.theperfect.core.model.search.IndexCheckpointRecord
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.IndexPauseReason
import com.theperfect.core.model.search.IndexRunStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RoomIndexControlStore(
  private val indexControlDao: IndexControlDao,
) : IndexControlStore {

  override fun observeCheckpoint(): Flow<IndexCheckpointRecord?> =
    indexControlDao.observeCheckpoint().map { it?.toDomain() }

  override suspend fun getCheckpoint(): IndexCheckpointRecord? =
    indexControlDao.getCheckpoint()?.toDomain()

  override suspend fun saveCheckpoint(record: IndexCheckpointRecord) {
    indexControlDao.upsertCheckpoint(record.toEntity())
  }

  override suspend fun clearCheckpoint() {
    indexControlDao.clearCheckpoint()
  }

  override fun observeExcludedFolders(): Flow<List<ExcludedFolderRecord>> =
    indexControlDao.observeExcludedFolders().map { rows -> rows.map { it.toDomain() } }

  override suspend fun getExcludedFolders(): List<ExcludedFolderRecord> =
    indexControlDao.getExcludedFolders().map { it.toDomain() }

  override suspend fun addExcludedFolder(record: ExcludedFolderRecord) {
    indexControlDao.upsertExcludedFolder(
      ExcludedFolderEntity(
        canonicalPath = record.canonicalPath,
        addedAtEpochMs = record.addedAtEpochMs,
      )
    )
  }

  override suspend fun removeExcludedFolder(canonicalPath: String) {
    indexControlDao.deleteExcludedFolder(canonicalPath)
  }

  private fun IndexCheckpointEntity.toDomain(): IndexCheckpointRecord = IndexCheckpointRecord(
    status = IndexRunStatus.valueOf(status),
    pauseReason = IndexPauseReason.valueOf(pauseReason),
    lastProcessedCanonicalPath = lastProcessedCanonicalPath,
    processedFilesCount = processedFilesCount,
    totalFilesCount = totalFilesCount,
    skippedFilesCount = skippedFilesCount,
    lastErrorCode = lastErrorCode,
    updatedAtEpochMs = updatedAtEpochMs,
  )

  private fun IndexCheckpointRecord.toEntity(): IndexCheckpointEntity = IndexCheckpointEntity(
    id = IndexCheckpointEntity.SINGLETON_ID,
    status = status.name,
    pauseReason = pauseReason.name,
    lastProcessedCanonicalPath = lastProcessedCanonicalPath,
    processedFilesCount = processedFilesCount,
    totalFilesCount = totalFilesCount,
    skippedFilesCount = skippedFilesCount,
    lastErrorCode = lastErrorCode,
    updatedAtEpochMs = updatedAtEpochMs,
  )

  private fun ExcludedFolderEntity.toDomain(): ExcludedFolderRecord = ExcludedFolderRecord(
    canonicalPath = canonicalPath,
    addedAtEpochMs = addedAtEpochMs,
  )
}
