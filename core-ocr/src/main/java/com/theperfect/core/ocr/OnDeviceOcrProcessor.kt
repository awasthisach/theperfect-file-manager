package com.theperfect.core.ocr

import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrCoverageSummary
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Strictly on-device OCR processor for Phase S2:
 * - Supports JPEG, PNG, WebP images and scanned PDFs (page rendered to bitmap -> OCR).
 * - Runs bundled Latin and Devanagari ML Kit recognizers (OD-19).
 * - Enforces unconditional vault exclusion (vault roots, symlinks into vault, the_perfect_vault.db*).
 * - Enforces the 50 MB S1 file-size cap before opening any file.
 * - Persists honest readiness states (PENDING, READY, FAILED, NOT_SUPPORTED) into the encrypted DB.
 * - Uses cooperative coroutine cancellation (zero global cancellation flags).
 */
class OnDeviceOcrProcessor(
  private val latinRecognizer: ScriptTextRecognizer,
  private val devanagariRecognizer: ScriptTextRecognizer,
  private val pageDecoder: OcrPageDecoder,
  private val ocrTextStore: OcrTextStore,
  private val maxFileSizeBytes: Long = IndexScanPolicy.DEFAULT_MAX_FILE_SIZE_BYTES,
  private val maxPdfPages: Int = DEFAULT_MAX_PDF_PAGES,
) : Closeable {

  init {
    require(latinRecognizer.isBundledOnDevice) { "Latin recognizer must be bundled on-device." }
    require(devanagariRecognizer.isBundledOnDevice) { "Devanagari recognizer must be bundled on-device." }
    require(maxFileSizeBytes > 0L) { "maxFileSizeBytes must be positive." }
    require(maxPdfPages > 0) { "maxPdfPages must be positive." }
  }

  suspend fun processFile(
    file: IndexedFileMetadata,
    policy: IndexScanPolicy,
    nowEpochMs: Long,
  ): OcrTextRecord = withContext(Dispatchers.IO) {
    processFileOnCurrentDispatcher(
      file = file,
      policy = policy,
      nowEpochMs = nowEpochMs,
    )
  }

  private suspend fun processFileOnCurrentDispatcher(
    file: IndexedFileMetadata,
    policy: IndexScanPolicy,
    nowEpochMs: Long,
  ): OcrTextRecord {
    currentCoroutineContext().ensureActive()

    // 1. Unconditional vault exclusion: never open, decode, OCR, or persist vault files.
    if (isForbiddenVaultPath(file.canonicalPath, policy.vaultRootPaths)) {
      return OcrTextRecord(
        canonicalPath = file.canonicalPath,
        sourceSizeBytes = file.sizeBytes,
        sourceLastModifiedEpochMs = file.lastModifiedEpochMs,
        status = OcrReadinessState.FAILED,
        extractedText = "",
        detectedScripts = emptySet(),
        pagesProcessed = 0,
        pagesTotal = 0,
        errorCode = OcrErrorCodes.VAULT_PATH_FORBIDDEN,
        updatedAtEpochMs = nowEpochMs,
      )
    }

    // 2. Honest media-type support check.
    val normalizedMime = file.mimeType.lowercase()
    if (normalizedMime !in SUPPORTED_OCR_MIME_TYPES) {
      val unsupported = OcrTextRecord(
        canonicalPath = file.canonicalPath,
        sourceSizeBytes = file.sizeBytes,
        sourceLastModifiedEpochMs = file.lastModifiedEpochMs,
        status = OcrReadinessState.NOT_SUPPORTED,
        extractedText = "",
        detectedScripts = emptySet(),
        pagesProcessed = 0,
        pagesTotal = 0,
        errorCode = OcrErrorCodes.UNSUPPORTED_MEDIA_TYPE,
        updatedAtEpochMs = nowEpochMs,
      )
      ocrTextStore.upsertOcrRecord(unsupported)
      return unsupported
    }

    // 3. Enforce 50 MB size limit (both metadata size and live on-disk file size).
    val effectiveSizeCap = minOf(policy.maxFileSizeBytes, maxFileSizeBytes)
    val diskFile = File(file.canonicalPath)
    if (file.sizeBytes > effectiveSizeCap || (diskFile.exists() && diskFile.length() > effectiveSizeCap)) {
      val tooLarge = OcrTextRecord(
        canonicalPath = file.canonicalPath,
        sourceSizeBytes = if (diskFile.exists()) maxOf(file.sizeBytes, diskFile.length()) else file.sizeBytes,
        sourceLastModifiedEpochMs = file.lastModifiedEpochMs,
        status = OcrReadinessState.NOT_SUPPORTED,
        extractedText = "",
        detectedScripts = emptySet(),
        pagesProcessed = 0,
        pagesTotal = 0,
        errorCode = OcrErrorCodes.EXCEEDS_SIZE_LIMIT,
        updatedAtEpochMs = nowEpochMs,
      )
      ocrTextStore.upsertOcrRecord(tooLarge)
      return tooLarge
    }

    // 4. Verify file exists and is readable before marking PENDING.
    if (!diskFile.exists() || !diskFile.isFile || !diskFile.canRead()) {
      val missing = OcrTextRecord(
        canonicalPath = file.canonicalPath,
        sourceSizeBytes = file.sizeBytes,
        sourceLastModifiedEpochMs = file.lastModifiedEpochMs,
        status = OcrReadinessState.FAILED,
        extractedText = "",
        detectedScripts = emptySet(),
        pagesProcessed = 0,
        pagesTotal = 0,
        errorCode = OcrErrorCodes.FILE_NOT_FOUND,
        updatedAtEpochMs = nowEpochMs,
      )
      ocrTextStore.upsertOcrRecord(missing)
      return missing
    }

    // Re-check canonical target on disk to prevent symlink swaps into vault after indexing.
    val resolvedCanonicalPath = try {
      diskFile.canonicalPath
    } catch (_: Exception) {
      file.canonicalPath
    }
    if (isForbiddenVaultPath(resolvedCanonicalPath, policy.vaultRootPaths)) {
      return OcrTextRecord(
        canonicalPath = file.canonicalPath,
        sourceSizeBytes = file.sizeBytes,
        sourceLastModifiedEpochMs = file.lastModifiedEpochMs,
        status = OcrReadinessState.FAILED,
        extractedText = "",
        detectedScripts = emptySet(),
        pagesProcessed = 0,
        pagesTotal = 0,
        errorCode = OcrErrorCodes.VAULT_PATH_FORBIDDEN,
        updatedAtEpochMs = nowEpochMs,
      )
    }

    // 5. Persist honest PENDING state before decoding/OCR starts.
    val pendingRecord = OcrTextRecord(
      canonicalPath = file.canonicalPath,
      sourceSizeBytes = diskFile.length(),
      sourceLastModifiedEpochMs = file.lastModifiedEpochMs,
      status = OcrReadinessState.PENDING,
      extractedText = "",
      detectedScripts = emptySet(),
      pagesProcessed = 0,
      pagesTotal = 0,
      errorCode = null,
      updatedAtEpochMs = nowEpochMs,
    )
    ocrTextStore.upsertOcrRecord(pendingRecord)

    // 6. Decode and run bundled Latin + Devanagari recognizers page-by-page.
    val pageTexts = mutableListOf<String>()
    val detectedScripts = linkedSetOf<OcrScript>()
    var pagesProcessed = 0
    var pagesTotal = 0

    return try {
      pagesTotal = pageDecoder.decodePages(
        file = diskFile,
        mimeType = normalizedMime,
        maxPdfPages = maxPdfPages,
      ) { _, reportedTotalPages, pageHandle ->
        currentCoroutineContext().ensureActive()
        pagesTotal = reportedTotalPages
        val latinText = latinRecognizer.recognize(pageHandle)
        currentCoroutineContext().ensureActive()
        val devanagariText = devanagariRecognizer.recognize(pageHandle)
        val merged = OcrScriptMerger.merge(
          latinRaw = latinText,
          devanagariRaw = devanagariText,
        )
        if (merged.text.isNotBlank()) {
          pageTexts.add(merged.text)
        }
        detectedScripts.addAll(merged.detectedScripts)
        pagesProcessed++
      }

      val readyRecord = OcrTextRecord(
        canonicalPath = file.canonicalPath,
        sourceSizeBytes = diskFile.length(),
        sourceLastModifiedEpochMs = file.lastModifiedEpochMs,
        status = OcrReadinessState.READY,
        extractedText = pageTexts.joinToString("\n\n"),
        detectedScripts = detectedScripts,
        pagesProcessed = pagesProcessed,
        pagesTotal = pagesTotal,
        errorCode = null,
        updatedAtEpochMs = nowEpochMs,
      )
      ocrTextStore.upsertOcrRecord(readyRecord)
      readyRecord
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (decodeError: OcrDecodeException) {
      val failedRecord = OcrTextRecord(
        canonicalPath = file.canonicalPath,
        sourceSizeBytes = diskFile.length(),
        sourceLastModifiedEpochMs = file.lastModifiedEpochMs,
        status = OcrReadinessState.FAILED,
        extractedText = "",
        detectedScripts = emptySet(),
        pagesProcessed = pagesProcessed,
        pagesTotal = pagesTotal,
        errorCode = decodeError.errorCode,
        updatedAtEpochMs = nowEpochMs,
      )
      ocrTextStore.upsertOcrRecord(failedRecord)
      failedRecord
    } catch (_: Exception) {
      val failedRecord = OcrTextRecord(
        canonicalPath = file.canonicalPath,
        sourceSizeBytes = diskFile.length(),
        sourceLastModifiedEpochMs = file.lastModifiedEpochMs,
        status = OcrReadinessState.FAILED,
        extractedText = "",
        detectedScripts = emptySet(),
        pagesProcessed = pagesProcessed,
        pagesTotal = pagesTotal,
        errorCode = OcrErrorCodes.OCR_ENGINE_FAILED,
        updatedAtEpochMs = nowEpochMs,
      )
      ocrTextStore.upsertOcrRecord(failedRecord)
      failedRecord
    }
  }

  /**
   * Produces honest coverage counts across indexed files (OD-12 compliant).
   */
  fun summarizeCoverage(
    indexedFiles: List<IndexedFileMetadata>,
    ocrRecords: List<OcrTextRecord>,
  ): OcrCoverageSummary {
    val byPath = ocrRecords.associateBy { it.canonicalPath }
    var ready = 0
    var pending = 0
    var failed = 0
    var notSupported = 0

    for (file in indexedFiles) {
      when (byPath[file.canonicalPath]?.status) {
        OcrReadinessState.READY -> ready++
        OcrReadinessState.FAILED -> failed++
        OcrReadinessState.NOT_SUPPORTED -> notSupported++
        OcrReadinessState.PENDING, null -> pending++
      }
    }

    return OcrCoverageSummary(
      totalFiles = indexedFiles.size,
      readyCount = ready,
      pendingCount = pending,
      failedCount = failed,
      notSupportedCount = notSupported,
    )
  }

  override fun close() {
    var firstError: Throwable? = null
    try {
      latinRecognizer.close()
    } catch (t: Throwable) {
      firstError = t
    }
    try {
      devanagariRecognizer.close()
    } catch (t: Throwable) {
      if (firstError == null) firstError = t
    }
    if (firstError != null) {
      throw firstError
    }
  }

  private fun isForbiddenVaultPath(
    path: String,
    vaultRootPaths: Set<String>,
  ): Boolean {
    val normalizedTarget = normalizeCanonical(path)
    val fileName = File(normalizedTarget).name
    if (fileName.startsWith(VAULT_DB_PREFIX)) {
      return true
    }
    return vaultRootPaths.any { root ->
      val normalizedRoot = normalizeCanonical(root)
      normalizedTarget == normalizedRoot || normalizedTarget.startsWith("$normalizedRoot/")
    }
  }

  private fun normalizeCanonical(path: String): String {
    val resolved = try {
      File(path).canonicalPath
    } catch (_: Exception) {
      path
    }
    return resolved.trimEnd('/')
  }

  companion object {
    const val DEFAULT_MAX_PDF_PAGES: Int = 50
    private const val VAULT_DB_PREFIX: String = "the_perfect_vault.db"

    val SUPPORTED_OCR_MIME_TYPES: Set<String> = setOf(
      "image/jpeg",
      "image/png",
      "image/webp",
      "application/pdf",
    )
  }
}
