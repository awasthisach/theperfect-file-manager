package com.theperfect.core.search

import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingModelReadiness
import com.theperfect.core.model.search.EmbeddingVectorRecord
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.ImageEmbeddingProvider
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexSkipReason
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.model.search.SkippedFileRecord
import com.theperfect.core.model.search.TextEmbeddingProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

data class EmbeddingIndexSummary(
  val textModelReadiness: EmbeddingModelReadiness,
  val imageModelReadiness: EmbeddingModelReadiness,
  val filesEmbeddedCount: Int,
  val chunksWrittenCount: Int,
  val unchangedFileCount: Int,
  val skippedFileCount: Int,
  val vaultRejectedCount: Int,
  val failedFileCount: Int,
  val skippedFiles: List<SkippedFileRecord> = emptyList(),
)

/**
 * Phase S3 incremental on-device embedding indexer.
 *
 * - Reads indexed metadata from [FileInventoryStore] and OCR text from [OcrTextStore].
 * - Never indexes vault paths, symlinks resolving into a vault root, `the_perfect_vault.db*`,
 *   or files exceeding [IndexScanPolicy.maxFileSizeBytes].
 * - Incremental: skips re-computing a file+modality when stored rows already match size,
 *   lastModifiedEpochMs, and active modelId.
 * - Atomic per file: calls [EmbeddingIndexStore.replaceEmbeddingsForFile] once per file+modality.
 * - Honest readiness: when a provider is not [EmbeddingModelReadiness.READY], writes zero fake
 *   vectors and reports the provider's exact readiness state.
 */
class SemanticEmbeddingIndexer(
  private val fileInventoryStore: FileInventoryStore,
  private val ocrTextStore: OcrTextStore,
  private val embeddingIndexStore: EmbeddingIndexStore,
  private val textProvider: TextEmbeddingProvider,
  private val imageProvider: ImageEmbeddingProvider = LicenseGatedImageEmbeddingProvider(),
  private val textChunker: TextChunker = TextChunker(),
  private val plainTextReader: (IndexedFileMetadata) -> String? = ::defaultPlainTextReader,
  private val imageBytesReader: (IndexedFileMetadata) -> ByteArray? = ::defaultImageBytesReader,
) {

  suspend fun indexPendingFiles(
    policy: IndexScanPolicy,
    nowEpochMs: Long,
  ): EmbeddingIndexSummary {
    val normalizedVaultRoots = policy.vaultRootPaths
      .mapNotNull { canonicalPathOrNull(File(it)) }
      .toSet()

    val indexedFiles = fileInventoryStore.getAllIndexedFiles()
    val ocrByPath = ocrTextStore.getAllOcrRecords().associateBy { it.canonicalPath }

    val effectiveMaxBytes = minOf(policy.maxFileSizeBytes, MAX_INDEXABLE_BYTES)
    var filesEmbedded = 0
    var chunksWritten = 0
    var unchangedFiles = 0
    var skippedFiles = 0
    val skippedFileRecords = mutableListOf<SkippedFileRecord>()
    var vaultRejected = 0
    var failedFiles = 0

    for (file in indexedFiles) {
      val canonical = canonicalPathOrNull(File(file.canonicalPath)) ?: file.canonicalPath
      if (isVaultOrDatabasePath(canonical, normalizedVaultRoots)) {
        // Defensively purge any pre-existing embeddings if a vault path ever appeared.
        embeddingIndexStore.deleteByCanonicalPath(file.canonicalPath)
        vaultRejected++
        continue
      }

      val diskFile = File(file.canonicalPath)
      val actualDiskBytes = if (diskFile.isFile) diskFile.length() else 0L
      if (file.sizeBytes > effectiveMaxBytes || actualDiskBytes > effectiveMaxBytes) {
        skippedFiles++
        skippedFileRecords.add(
          SkippedFileRecord(
            path = file.canonicalPath,
            reason = IndexSkipReason.EXCEEDS_SIZE_LIMIT,
          )
        )
        continue
      }

      val needsEmbeddingLookup = textProvider.readiness == EmbeddingModelReadiness.READY ||
        (file.mediaType == IndexableMediaType.IMAGE && imageProvider.readiness == EmbeddingModelReadiness.READY)
      val existingForFile = if (needsEmbeddingLookup) {
        embeddingIndexStore.getEmbeddingsForFile(file.canonicalPath)
      } else {
        emptyList()
      }
      var fileUpdatedAnyModality = false
      var fileHadUnchangedModality = false
      var fileFailedAnyModality = false

      // 1. Text embedding path (plain text files + READY OCR outputs for images/PDFs).
      val textPayload = resolveTextPayload(file = file, ocrText = ocrByPath[file.canonicalPath])
      if (textPayload != null) {
        if (textProvider.readiness == EmbeddingModelReadiness.READY) {
          val existingText = existingForFile.filter { it.modality == EmbeddingModality.TEXT }
          if (isUpToDate(existingText, file, textProvider.modelId)) {
            fileHadUnchangedModality = true
          } else {
            val chunks = textChunker.chunk(textPayload)
            if (chunks.isEmpty()) {
              skippedFiles++
            } else {
              val vectors = mutableListOf<EmbeddingVectorRecord>()
              var chunkFailed = false
              for ((index, chunkText) in chunks.withIndex()) {
                val raw = textProvider.embedText(chunkText)
                val normalized = raw?.let(VectorMath::l2Normalize)
                if (normalized == null || normalized.size != textProvider.vectorDimension) {
                  chunkFailed = true
                  break
                }
                vectors.add(
                  EmbeddingVectorRecord(
                    canonicalPath = file.canonicalPath,
                    chunkIndex = index,
                    modality = EmbeddingModality.TEXT,
                    modelId = textProvider.modelId,
                    vector = normalized,
                    sourceSizeBytes = file.sizeBytes,
                    sourceLastModifiedEpochMs = file.lastModifiedEpochMs,
                    updatedAtEpochMs = nowEpochMs,
                  )
                )
              }
              if (chunkFailed || vectors.isEmpty()) {
                fileFailedAnyModality = true
              } else {
                embeddingIndexStore.replaceEmbeddingsForFile(
                  canonicalPath = file.canonicalPath,
                  modality = EmbeddingModality.TEXT,
                  records = vectors,
                )
                chunksWritten += vectors.size
                fileUpdatedAnyModality = true
              }
            }
          }
        } else {
          skippedFiles++
        }
      }

      // 2. Image embedding path (JPEG / PNG / WebP images when an image model is READY).
      if (file.mediaType == IndexableMediaType.IMAGE) {
        if (imageProvider.readiness == EmbeddingModelReadiness.READY) {
          val existingImage = existingForFile.filter { it.modality == EmbeddingModality.IMAGE }
          if (isUpToDate(existingImage, file, imageProvider.modelId)) {
            fileHadUnchangedModality = true
          } else {
            val bytes = imageBytesReader(file)
            val raw = bytes?.let { imageProvider.embedImageBytes(it, file.mimeType) }
            val normalized = raw?.let(VectorMath::l2Normalize)
            if (normalized == null || normalized.size != imageProvider.vectorDimension) {
              fileFailedAnyModality = true
            } else {
              embeddingIndexStore.replaceEmbeddingsForFile(
                canonicalPath = file.canonicalPath,
                modality = EmbeddingModality.IMAGE,
                records = listOf(
                  EmbeddingVectorRecord(
                    canonicalPath = file.canonicalPath,
                    chunkIndex = 0,
                    modality = EmbeddingModality.IMAGE,
                    modelId = imageProvider.modelId,
                    vector = normalized,
                    sourceSizeBytes = file.sizeBytes,
                    sourceLastModifiedEpochMs = file.lastModifiedEpochMs,
                    updatedAtEpochMs = nowEpochMs,
                  )
                ),
              )
              chunksWritten += 1
              fileUpdatedAnyModality = true
            }
          }
        } else if (textPayload == null) {
          skippedFiles++
        }
      }

      when {
        fileFailedAnyModality -> failedFiles++
        fileUpdatedAnyModality -> filesEmbedded++
        fileHadUnchangedModality -> unchangedFiles++
      }
    }

    return EmbeddingIndexSummary(
      textModelReadiness = textProvider.readiness,
      imageModelReadiness = imageProvider.readiness,
      filesEmbeddedCount = filesEmbedded,
      chunksWrittenCount = chunksWritten,
      unchangedFileCount = unchangedFiles,
      skippedFileCount = skippedFiles,
      vaultRejectedCount = vaultRejected,
      failedFileCount = failedFiles,
      skippedFiles = skippedFileRecords.toList(),
    )
  }

  /**
   * Clears all stored embeddings without removing file metadata inventory.
   */
  suspend fun clearAllEmbeddings() {
    embeddingIndexStore.deleteAll()
  }

  /**
   * One-action complete search index deletion (docs/SEMANTIC_SEARCH_V2_PLAN.md Section 4 & 8).
   * Explicitly wipes embeddings, OCR text, and file metadata inventory.
   */
  suspend fun deleteEntireSearchIndex() {
    embeddingIndexStore.deleteAll()
    ocrTextStore.deleteAll()
    fileInventoryStore.deleteAll()
  }

  private fun resolveTextPayload(
    file: IndexedFileMetadata,
    ocrText: com.theperfect.core.model.search.OcrTextRecord?,
  ): String? {
    if (ocrText != null &&
      ocrText.status == OcrReadinessState.READY &&
      ocrText.extractedText.isNotBlank()
    ) {
      return ocrText.extractedText
    }
    if (file.mediaType == IndexableMediaType.TEXT) {
      return plainTextReader(file)?.takeIf { it.isNotBlank() }
    }
    return null
  }

  private fun isUpToDate(
    existing: List<EmbeddingVectorRecord>,
    file: IndexedFileMetadata,
    activeModelId: String,
  ): Boolean {
    if (existing.isEmpty()) return false
    return existing.all { row ->
      row.modelId == activeModelId &&
        row.sourceSizeBytes == file.sizeBytes &&
        row.sourceLastModifiedEpochMs == file.lastModifiedEpochMs
    }
  }

  companion object {
    const val MAX_INDEXABLE_BYTES: Long = 10L * 1024L * 1024L
    private const val READ_BUFFER_BYTES: Int = 8 * 1024
    internal const val VAULT_DB_PREFIX: String = "the_perfect_vault.db"

    internal fun isVaultOrDatabasePath(
      canonicalPath: String,
      normalizedVaultRoots: Set<String>,
    ): Boolean {
      val fileName = File(canonicalPath).name
      if (fileName.startsWith(VAULT_DB_PREFIX)) return true
      return normalizedVaultRoots.any { root ->
        val cleanRoot = root.trimEnd(File.separatorChar)
        canonicalPath == cleanRoot || canonicalPath.startsWith("$cleanRoot${File.separatorChar}")
      }
    }

    internal fun canonicalPathOrNull(file: File): String? =
      try {
        file.canonicalPath
      } catch (_: IOException) {
        null
      }

    internal fun readBoundedBytes(
      diskFile: File,
      maxBytes: Long = MAX_INDEXABLE_BYTES,
    ): ByteArray? {
      if (!diskFile.isFile || !diskFile.canRead()) return null
      if (diskFile.length() > maxBytes) return null
      return try {
        diskFile.inputStream().use { input ->
          val output = ByteArrayOutputStream()
          val buffer = ByteArray(READ_BUFFER_BYTES)
          var totalRead = 0L
          while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            totalRead += read
            if (totalRead > maxBytes) return null
            output.write(buffer, 0, read)
          }
          output.toByteArray()
        }
      } catch (_: IOException) {
        null
      }
    }

    private fun defaultPlainTextReader(file: IndexedFileMetadata): String? {
      val bytes = readBoundedBytes(File(file.canonicalPath), MAX_INDEXABLE_BYTES) ?: return null
      return String(bytes, Charsets.UTF_8)
    }

    private fun defaultImageBytesReader(file: IndexedFileMetadata): ByteArray? =
      readBoundedBytes(File(file.canonicalPath), MAX_INDEXABLE_BYTES)
  }
}
