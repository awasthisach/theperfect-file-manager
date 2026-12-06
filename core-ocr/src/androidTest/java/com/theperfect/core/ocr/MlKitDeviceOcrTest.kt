package com.theperfect.core.ocr

import androidx.test.platform.app.InstrumentationRegistry
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DEVICE-ONLY Android test executing the REAL bundled ML Kit Text Recognition v2 models
 * (Latin + Devanagari) and Android `BitmapFactory` + `PdfRenderer` decoder against the committed
 * static fixtures (`english_sample.png`, `devanagari_sample.png`, `scanned_sample.pdf`).
 *
 * STATUS: NOT VERIFIED in sandbox or JVM CI (ML Kit native `.so` models require real Android
 * hardware; do NOT claim green accuracy until executed on a physical device via
 * `connectedDebugAndroidTest`).
 */
class MlKitDeviceOcrTest {

  private class InMemoryDeviceOcrStore : OcrTextStore {
    private val map = linkedMapOf<String, OcrTextRecord>()
    private val flow = MutableStateFlow<List<OcrTextRecord>>(emptyList())

    override fun observeAllOcrRecords(): Flow<List<OcrTextRecord>> = flow
    override suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord? = map[canonicalPath]
    override suspend fun getAllOcrRecords(): List<OcrTextRecord> = map.values.toList()
    override suspend fun upsertOcrRecord(record: OcrTextRecord) {
      map[record.canonicalPath] = record
      flow.value = map.values.toList()
    }
    override suspend fun deleteByCanonicalPath(canonicalPath: String) {
      map.remove(canonicalPath)
      flow.value = map.values.toList()
    }
    override suspend fun deleteAll() {
      map.clear()
      flow.value = emptyList()
    }
  }

  private fun copyFixtureToCache(assetName: String, workDir: File): File {
    val testContext = InstrumentationRegistry.getInstrumentation().context
    val outFile = File(workDir, assetName)
    testContext.assets.open("ocr_fixtures/$assetName").use { input ->
      outFile.outputStream().use { output -> input.copyTo(output) }
    }
    return outFile
  }

  @Test
  fun deviceOnly_realBundledMlKit_extractsEnglishDevanagariAndScannedPdfText() = runBlocking {
    val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
    val workDir = File(targetContext.cacheDir, "s2_device_ocr_fixtures").apply {
      deleteRecursively()
      mkdirs()
    }
    val vaultDir = File(targetContext.cacheDir, "s2_device_vault_excluded").apply {
      deleteRecursively()
      mkdirs()
    }

    try {
      val englishPng = copyFixtureToCache("english_sample.png", workDir)
      val devanagariPng = copyFixtureToCache("devanagari_sample.png", workDir)
      val scannedPdf = copyFixtureToCache("scanned_sample.pdf", workDir)

      val store = InMemoryDeviceOcrStore()
      val policy = IndexScanPolicy(vaultRootPaths = setOf(vaultDir.canonicalPath))

      OnDeviceOcrProcessor(
        latinRecognizer = MlKitBundledTextRecognizer.latin(),
        devanagariRecognizer = MlKitBundledTextRecognizer.devanagari(),
        pageDecoder = AndroidOcrPageDecoder(),
        ocrTextStore = store,
      ).use { processor ->
        val englishRecord = processor.processFile(
          file = IndexedFileMetadata(
            canonicalPath = englishPng.canonicalPath,
            volumeId = "primary",
            displayName = englishPng.name,
            mimeType = "image/png",
            mediaType = IndexableMediaType.IMAGE,
            sizeBytes = englishPng.length(),
            lastModifiedEpochMs = englishPng.lastModified(),
            indexedAtEpochMs = System.currentTimeMillis(),
          ),
          policy = policy,
          nowEpochMs = System.currentTimeMillis(),
        )
        assertEquals(OcrReadinessState.READY, englishRecord.status)
        assertTrue(
          "Expected Latin script detection on english_sample.png",
          OcrScript.LATIN in englishRecord.detectedScripts,
        )
        assertTrue(
          "Expected ML Kit to recognize 'INVOICE' and '4200' on english_sample.png, got: ${englishRecord.extractedText}",
          englishRecord.extractedText.contains("INVOICE", ignoreCase = true) &&
            englishRecord.extractedText.contains("4200"),
        )

        val devanagariRecord = processor.processFile(
          file = IndexedFileMetadata(
            canonicalPath = devanagariPng.canonicalPath,
            volumeId = "primary",
            displayName = devanagariPng.name,
            mimeType = "image/png",
            mediaType = IndexableMediaType.IMAGE,
            sizeBytes = devanagariPng.length(),
            lastModifiedEpochMs = devanagariPng.lastModified(),
            indexedAtEpochMs = System.currentTimeMillis(),
          ),
          policy = policy,
          nowEpochMs = System.currentTimeMillis(),
        )
        assertEquals(OcrReadinessState.READY, devanagariRecord.status)
        assertTrue(
          "Expected Devanagari script detection on devanagari_sample.png",
          OcrScript.DEVANAGARI in devanagariRecord.detectedScripts,
        )
        assertTrue(
          "Expected ML Kit to recognize Devanagari text ('रसीद'/'राशि') and '108' on devanagari_sample.png, got: ${devanagariRecord.extractedText}",
          (devanagariRecord.extractedText.contains("रसीद") || devanagariRecord.extractedText.contains("राशि")) &&
            devanagariRecord.extractedText.contains("108"),
        )

        val pdfRecord = processor.processFile(
          file = IndexedFileMetadata(
            canonicalPath = scannedPdf.canonicalPath,
            volumeId = "primary",
            displayName = scannedPdf.name,
            mimeType = "application/pdf",
            mediaType = IndexableMediaType.PDF,
            sizeBytes = scannedPdf.length(),
            lastModifiedEpochMs = scannedPdf.lastModified(),
            indexedAtEpochMs = System.currentTimeMillis(),
          ),
          policy = policy,
          nowEpochMs = System.currentTimeMillis(),
        )
        assertEquals(OcrReadinessState.READY, pdfRecord.status)
        assertEquals(1, pdfRecord.pagesProcessed)
        assertEquals(1, pdfRecord.pagesTotal)
        assertTrue(
          "Expected ML Kit + PdfRenderer to recognize 'SCANNED' and '9042' on scanned_sample.pdf, got: ${pdfRecord.extractedText}",
          pdfRecord.extractedText.contains("SCANNED", ignoreCase = true) &&
            pdfRecord.extractedText.contains("9042"),
        )
      }
    } finally {
      workDir.deleteRecursively()
      vaultDir.deleteRecursively()
    }
  }
}
