package com.theperfectfilemanager

import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingVectorRecord
import com.theperfect.core.model.search.ExcludedFolderRecord
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexCheckpointRecord
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.security.VaultLockedException
import com.theperfect.feature.vault.VaultSessionController
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

internal fun <S : Closeable> sessionBoundIndexStores(
  controller: VaultSessionController<S>,
  expectedSession: S,
  storesForSession: (S) -> SearchIndexStores,
): SearchIndexStores {
  val sessionAccess = SessionAccess(controller, expectedSession, storesForSession)
  return SearchIndexStores(
    fileInventoryStore = SessionBoundFileInventoryStore(sessionAccess),
    ocrTextStore = SessionBoundOcrTextStore(sessionAccess),
    embeddingIndexStore = SessionBoundEmbeddingIndexStore(sessionAccess),
    indexControlStore = SessionBoundIndexControlStore(sessionAccess),
  )
}

private class SessionAccess<S : Closeable>(
  private val controller: VaultSessionController<S>,
  private val expectedSession: S,
  private val storesForSession: (S) -> SearchIndexStores,
) {
  suspend fun <T> runSuspending(block: suspend (SearchIndexStores) -> T): T =
    controller.withUnlockedSessionSuspending { activeSession ->
      if (activeSession !== expectedSession) {
        throw VaultLockedException("Vault session changed; index access is no longer available.")
      }
      block(storesForSession(activeSession))
    }

  fun <T> observe(source: (SearchIndexStores) -> Flow<T>): Flow<T> = channelFlow {
    val generation = controller.sessionGeneration.value
    val observationScope = this
    val lockWatcher = launch(Dispatchers.IO) {
      controller.sessionGeneration.first { it != generation }
      observationScope.cancel(CancellationException("Vault session changed."))
    }

    try {
      controller.withUnlockedSessionSuspending { activeSession ->
        if (activeSession !== expectedSession) {
          throw VaultLockedException("Vault session changed; index access is no longer available.")
        }
        source(storesForSession(activeSession)).collect { value ->
          send(value)
        }
      }
    } finally {
      lockWatcher.cancel()
    }
  }
}

private class SessionBoundFileInventoryStore<S : Closeable>(
  private val access: SessionAccess<S>,
) : FileInventoryStore {
  override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> =
    access.observe { it.fileInventoryStore.observeIndexedFiles() }

  override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> =
    access.runSuspending { it.fileInventoryStore.getAllIndexedFiles() }

  override suspend fun countIndexedFiles(): Int =
    access.runSuspending { it.fileInventoryStore.countIndexedFiles() }

  override suspend fun getIndexedFilesByPaths(
    canonicalPaths: Collection<String>,
  ): List<IndexedFileMetadata> =
    access.runSuspending { it.fileInventoryStore.getIndexedFilesByPaths(canonicalPaths) }

  override suspend fun searchByDisplayName(
    query: String,
    limit: Int,
    afterCanonicalPath: String,
  ): List<IndexedFileMetadata> =
    access.runSuspending {
      it.fileInventoryStore.searchByDisplayName(query, limit, afterCanonicalPath)
    }

  override suspend fun upsertFile(record: IndexedFileMetadata) {
    access.runSuspending { it.fileInventoryStore.upsertFile(record) }
  }

  override suspend fun deleteByCanonicalPath(canonicalPath: String) {
    access.runSuspending { it.fileInventoryStore.deleteByCanonicalPath(canonicalPath) }
  }

  override suspend fun deleteAll() {
    access.runSuspending { it.fileInventoryStore.deleteAll() }
  }
}

private class SessionBoundOcrTextStore<S : Closeable>(
  private val access: SessionAccess<S>,
) : OcrTextStore {
  override fun observeAllOcrRecords(): Flow<List<OcrTextRecord>> =
    access.observe { it.ocrTextStore.observeAllOcrRecords() }

  override suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord? =
    access.runSuspending { it.ocrTextStore.getOcrRecord(canonicalPath) }

  override suspend fun getAllOcrRecords(): List<OcrTextRecord> =
    access.runSuspending { it.ocrTextStore.getAllOcrRecords() }

  override suspend fun searchReadyByExtractedText(
    query: String,
    limit: Int,
    afterCanonicalPath: String,
  ): List<OcrTextRecord> =
    access.runSuspending {
      it.ocrTextStore.searchReadyByExtractedText(query, limit, afterCanonicalPath)
    }

  override suspend fun upsertOcrRecord(record: OcrTextRecord) {
    access.runSuspending { it.ocrTextStore.upsertOcrRecord(record) }
  }

  override suspend fun deleteByCanonicalPath(canonicalPath: String) {
    access.runSuspending { it.ocrTextStore.deleteByCanonicalPath(canonicalPath) }
  }

  override suspend fun deleteAll() {
    access.runSuspending { it.ocrTextStore.deleteAll() }
  }
}

private class SessionBoundEmbeddingIndexStore<S : Closeable>(
  private val access: SessionAccess<S>,
) : EmbeddingIndexStore {
  override fun observeEmbeddingCount(): Flow<Int> =
    access.observe { it.embeddingIndexStore.observeEmbeddingCount() }

  override suspend fun getEmbeddingsForFile(canonicalPath: String): List<EmbeddingVectorRecord> =
    access.runSuspending { it.embeddingIndexStore.getEmbeddingsForFile(canonicalPath) }

  override suspend fun getEmbeddingsByModality(modality: EmbeddingModality): List<EmbeddingVectorRecord> =
    access.runSuspending { it.embeddingIndexStore.getEmbeddingsByModality(modality) }

  override suspend fun getAllEmbeddings(): List<EmbeddingVectorRecord> =
    access.runSuspending { it.embeddingIndexStore.getAllEmbeddings() }

  override suspend fun forEachEmbeddingByModality(
    modality: EmbeddingModality,
    visit: (EmbeddingVectorRecord) -> Unit,
  ) {
    access.runSuspending {
      it.embeddingIndexStore.forEachEmbeddingByModality(modality, visit)
    }
  }

  override suspend fun countEmbeddedFiles(): Int =
    access.runSuspending { it.embeddingIndexStore.countEmbeddedFiles() }

  override suspend fun replaceEmbeddingsForFile(
    canonicalPath: String,
    modality: EmbeddingModality,
    records: List<EmbeddingVectorRecord>,
  ) {
    access.runSuspending {
      it.embeddingIndexStore.replaceEmbeddingsForFile(canonicalPath, modality, records)
    }
  }

  override suspend fun deleteByCanonicalPath(canonicalPath: String) {
    access.runSuspending { it.embeddingIndexStore.deleteByCanonicalPath(canonicalPath) }
  }

  override suspend fun deleteAll() {
    access.runSuspending { it.embeddingIndexStore.deleteAll() }
  }
}

private class SessionBoundIndexControlStore<S : Closeable>(
  private val access: SessionAccess<S>,
) : IndexControlStore {
  override fun observeCheckpoint(): Flow<IndexCheckpointRecord?> =
    access.observe { it.indexControlStore.observeCheckpoint() }

  override suspend fun getCheckpoint(): IndexCheckpointRecord? =
    access.runSuspending { it.indexControlStore.getCheckpoint() }

  override suspend fun saveCheckpoint(record: IndexCheckpointRecord) {
    access.runSuspending { it.indexControlStore.saveCheckpoint(record) }
  }

  override suspend fun clearCheckpoint() {
    access.runSuspending { it.indexControlStore.clearCheckpoint() }
  }

  override fun observeExcludedFolders(): Flow<List<ExcludedFolderRecord>> =
    access.observe { it.indexControlStore.observeExcludedFolders() }

  override suspend fun getExcludedFolders(): List<ExcludedFolderRecord> =
    access.runSuspending { it.indexControlStore.getExcludedFolders() }

  override suspend fun addExcludedFolder(record: ExcludedFolderRecord) {
    access.runSuspending { it.indexControlStore.addExcludedFolder(record) }
  }

  override suspend fun removeExcludedFolder(canonicalPath: String) {
    access.runSuspending { it.indexControlStore.removeExcludedFolder(canonicalPath) }
  }
}
