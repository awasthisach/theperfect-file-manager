package com.theperfect.core.data.repository

import com.theperfect.core.data.dao.IndexedFileDao
import com.theperfect.core.data.entity.IndexedFileEntity
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RoomFileInventoryStore(
  private val indexedFileDao: IndexedFileDao,
) : FileInventoryStore {

  override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> =
    indexedFileDao.observeAll().map { entities -> entities.map { it.toDomain() } }

  override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> =
    indexedFileDao.getAll().map { it.toDomain() }

  override suspend fun countIndexedFiles(): Int = indexedFileDao.countAll()

  override suspend fun getIndexedFilesByPaths(canonicalPaths: Collection<String>): List<IndexedFileMetadata> {
    if (canonicalPaths.isEmpty()) return emptyList()
    return canonicalPaths
      .distinct()
      .chunked(SQL_IN_CLAUSE_CHUNK_SIZE)
      .flatMap { chunk -> indexedFileDao.getByPaths(chunk) }
      .map { it.toDomain() }
  }

  override suspend fun searchByDisplayName(
    query: String,
    limit: Int,
    afterCanonicalPath: String,
  ): List<IndexedFileMetadata> {
    if (limit <= 0) return emptyList()
    return indexedFileDao.searchByDisplayName(
      queryPattern = toSqlLikePattern(query),
      afterCanonicalPath = afterCanonicalPath,
      limit = limit,
    ).map { it.toDomain() }
  }

  override suspend fun upsertFile(record: IndexedFileMetadata) {
    indexedFileDao.upsert(record.toEntity())
  }

  override suspend fun deleteByCanonicalPath(canonicalPath: String) {
    indexedFileDao.deleteByPath(canonicalPath)
  }

  override suspend fun deleteAll() {
    indexedFileDao.deleteAll()
  }

  private fun IndexedFileEntity.toDomain(): IndexedFileMetadata = IndexedFileMetadata(
    canonicalPath = canonicalPath,
    volumeId = volumeId,
    displayName = displayName,
    mimeType = mimeType,
    mediaType = parseMediaTypeOrDefault(mediaType),
    sizeBytes = sizeBytes,
    lastModifiedEpochMs = lastModifiedEpochMs,
    indexedAtEpochMs = indexedAtEpochMs,
  )

  private fun IndexedFileMetadata.toEntity(): IndexedFileEntity = IndexedFileEntity(
    canonicalPath = canonicalPath,
    volumeId = volumeId,
    displayName = displayName,
    mimeType = mimeType,
    mediaType = mediaType.name,
    sizeBytes = sizeBytes,
    lastModifiedEpochMs = lastModifiedEpochMs,
    indexedAtEpochMs = indexedAtEpochMs,
  )

  internal companion object {
    /**
     * Fallback used when a stored `media_type` value is unknown or corrupted.
     * [IndexableMediaType.DOCUMENT] avoids attempting raw image decoding or plain-text reading
     * on an unrecognized media type.
     */
    val DEFAULT_MEDIA_TYPE: IndexableMediaType = IndexableMediaType.DOCUMENT

    fun parseMediaTypeOrDefault(raw: String): IndexableMediaType =
      decodeEnumOrDefault(raw = raw, default = DEFAULT_MEDIA_TYPE, field = "media_type")

    private const val SQL_IN_CLAUSE_CHUNK_SIZE: Int = 500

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
