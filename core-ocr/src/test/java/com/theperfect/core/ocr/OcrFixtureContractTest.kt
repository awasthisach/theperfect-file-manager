package com.theperfect.core.ocr

import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * JVM fixture contract tests validating the committed static OCR fixtures on disk:
 * - `ocr_fixtures/english_sample.png`
 * - `ocr_fixtures/devanagari_sample.png`
 * - `ocr_fixtures/scanned_sample.pdf`
 *
 * IMPORTANT HONESTY NOTICE (DEVICE-ONLY BOUNDARY):
 * Real ML Kit native inference (`MlKitBundledTextRecognizer` + `AndroidOcrPageDecoder`) cannot run
 * on a Linux JVM without an Android device. Real ML Kit recognition accuracy against these exact
 * fixtures lives in `core-ocr/src/androidTest/java/com/theperfect/core/ocr/MlKitDeviceOcrTest.kt`
 * and remains `NOT VERIFIED` until executed on physical Android hardware.
 */
class OcrFixtureContractTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class FixtureStore : OcrTextStore {
    private val records = linkedMapOf<String, OcrTextRecord>()
    private val flow = MutableStateFlow<List<OcrTextRecord>>(emptyList())

    override fun observeAllOcrRecords(): Flow<List<OcrTextRecord>> = flow
    override suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord? = records[canonicalPath]
    override suspend fun getAllOcrRecords(): List<OcrTextRecord> = records.values.toList()
    override suspend fun upsertOcrRecord(record: OcrTextRecord) {
      records[record.canonicalPath] = record
      flow.value = records.values.toList()
    }
    override suspend fun deleteByCanonicalPath(canonicalPath: String) {
      records.remove(canonicalPath)
      flow.value = records.values.toList()
    }
    override suspend fun deleteAll() {
      records.clear()
      flow.value = emptyList()
    }
  }

  private fun readResourceBytes(resourceName: String): ByteArray {
    val stream = javaClass.classLoader?.getResourceAsStream("ocr_fixtures/$resourceName")
    assertNotNull("Expected committed fixture missing: ocr_fixtures/$resourceName", stream)
    return stream!!.use { it.readBytes() }
  }

  private fun readExpectedFixtureText(resourceName: String): String =
    readResourceBytes(resourceName).toString(Charsets.UTF_8).trim()

  private fun countDarkPixels(file: File): Int {
    val img = ImageIO.read(file)
    assertNotNull("ImageIO must decode ${file.name}", img)
    var dark = 0
    for (y in 0 until img.height) {
      for (x in 0 until img.width) {
        val rgb = img.getRGB(x, y)
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        if (r < 128 && g < 128 && b < 128) dark++
      }
    }
    return dark
  }

  @Test
  fun committedBinaryFixtures_existUnder100KbWithValidPngAndScannedPdfStructure() {
    val englishBytes = readResourceBytes("english_sample.png")
    val devanagariBytes = readResourceBytes("devanagari_sample.png")
    val scannedPdfBytes = readResourceBytes("scanned_sample.pdf")

    val totalBytes = englishBytes.size + devanagariBytes.size + scannedPdfBytes.size
    assertTrue("All 3 binary fixtures must be non-empty", englishBytes.isNotEmpty() && devanagariBytes.isNotEmpty() && scannedPdfBytes.isNotEmpty())
    assertTrue("Total binary fixture size ($totalBytes bytes) must remain under 100 KB", totalBytes < 100 * 1024)

    val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    assertArrayEquals("english_sample.png must have valid PNG header", pngMagic, englishBytes.copyOfRange(0, 8))
    assertArrayEquals("devanagari_sample.png must have valid PNG header", pngMagic, devanagariBytes.copyOfRange(0, 8))

    val fixturesDir = tempFolder.newFolder("verify_fixtures")
    val englishFile = File(fixturesDir, "english_sample.png").apply { writeBytes(englishBytes) }
    val devanagariFile = File(fixturesDir, "devanagari_sample.png").apply { writeBytes(devanagariBytes) }

    val enImg = ImageIO.read(englishFile)
    val hiImg = ImageIO.read(devanagariFile)
    assertEquals(640, enImg.width)
    assertEquals(210, enImg.height)
    assertEquals(640, hiImg.width)
    assertEquals(210, hiImg.height)
    assertTrue("english_sample.png must contain rendered text strokes", countDarkPixels(englishFile) > 500)
    assertTrue("devanagari_sample.png must contain rendered Devanagari strokes", countDarkPixels(devanagariFile) > 500)

    // Verify scanned_sample.pdf is a valid 1-page PDF 1.4 containing an embedded raster image (no text layer).
    val pdfAscii = scannedPdfBytes.toString(Charsets.ISO_8859_1)
    assertTrue("scanned_sample.pdf must start with %PDF-1.4", pdfAscii.startsWith("%PDF-1.4"))
    assertTrue("scanned_sample.pdf must declare 1 page", pdfAscii.contains("/Count 1"))
    assertTrue("scanned_sample.pdf must embed a raster image XObject", pdfAscii.contains("/Subtype /Image"))
    assertTrue("scanned_sample.pdf must end with %%EOF", pdfAscii.trimEnd().endsWith("%%EOF"))
    assertFalse("scanned_sample.pdf must be image-only (no PDF text Tj operator)", pdfAscii.contains(" Tj"))
  }

  @Test
  fun committedFixtures_exerciseOcrProcessorPipelineContractOnJvm_realMlKitIsDeviceOnly() = runTest {
    val englishExpected = readExpectedFixtureText("english_sample.expected.txt")
    val devanagariExpected = readExpectedFixtureText("devanagari_sample.expected.txt")
    val scannedPdfExpected = readExpectedFixtureText("scanned_sample.expected.txt")
    assertTrue(OcrScriptMerger.containsLatin(englishExpected))
    assertTrue(OcrScriptMerger.containsDevanagari(devanagariExpected))
    assertTrue(OcrScriptMerger.containsLatin(scannedPdfExpected))

    val vaultDir = tempFolder.newFolder("vault")
    val fixturesDir = tempFolder.newFolder("fixtures")
    val englishPng = File(fixturesDir, "english_sample.png").apply { writeBytes(readResourceBytes("english_sample.png")) }
    val devanagariPng = File(fixturesDir, "devanagari_sample.png").apply { writeBytes(readResourceBytes("devanagari_sample.png")) }
    val scannedPdf = File(fixturesDir, "scanned_sample.pdf").apply { writeBytes(readResourceBytes("scanned_sample.pdf")) }

    val fixtureDecoder = object : OcrPageDecoder {
      override suspend fun decodePages(
        file: File,
        mimeType: String,
        maxPdfPages: Int,
        onPage: suspend (pageIndex: Int, totalPages: Int, page: OcrPageHandle) -> Unit,
      ): Int {
        if (mimeType == "application/pdf") {
          onPage(0, 1, OcrPageHandle.FixturePageHandle(file.canonicalPath, 0, 640, 210))
          return 1
        }
        val img = ImageIO.read(file)
          ?: throw OcrDecodeException(OcrErrorCodes.DECODE_FAILED, "Fixture PNG unreadable")
        onPage(0, 1, OcrPageHandle.FixturePageHandle(file.canonicalPath, 0, img.width, img.height))
        return 1
      }
    }

    val fixtureLatinRecognizer = object : ScriptTextRecognizer {
      override val script: OcrScript = OcrScript.LATIN
      override val isBundledOnDevice: Boolean = true
      override suspend fun recognize(page: OcrPageHandle): String {
        val handle = page as OcrPageHandle.FixturePageHandle
        return when (handle.fixturePath) {
          englishPng.canonicalPath -> englishExpected
          scannedPdf.canonicalPath -> scannedPdfExpected
          else -> ""
        }
      }
      override fun close() = Unit
    }

    val fixtureDevanagariRecognizer = object : ScriptTextRecognizer {
      override val script: OcrScript = OcrScript.DEVANAGARI
      override val isBundledOnDevice: Boolean = true
      override suspend fun recognize(page: OcrPageHandle): String {
        val handle = page as OcrPageHandle.FixturePageHandle
        return if (handle.fixturePath == devanagariPng.canonicalPath) devanagariExpected else ""
      }
      override fun close() = Unit
    }

    val store = FixtureStore()
    val policy = IndexScanPolicy(vaultRootPaths = setOf(vaultDir.canonicalPath))
    val processor = OnDeviceOcrProcessor(
      latinRecognizer = fixtureLatinRecognizer,
      devanagariRecognizer = fixtureDevanagariRecognizer,
      pageDecoder = fixtureDecoder,
      ocrTextStore = store,
    )

    val englishRecord = processor.processFile(
      file = IndexedFileMetadata(
        canonicalPath = englishPng.canonicalPath,
        volumeId = "primary",
        displayName = englishPng.name,
        mimeType = "image/png",
        mediaType = IndexableMediaType.IMAGE,
        sizeBytes = englishPng.length(),
        lastModifiedEpochMs = 1000L,
        indexedAtEpochMs = 2000L,
      ),
      policy = policy,
      nowEpochMs = 3000L,
    )
    val devanagariRecord = processor.processFile(
      file = IndexedFileMetadata(
        canonicalPath = devanagariPng.canonicalPath,
        volumeId = "primary",
        displayName = devanagariPng.name,
        mimeType = "image/png",
        mediaType = IndexableMediaType.IMAGE,
        sizeBytes = devanagariPng.length(),
        lastModifiedEpochMs = 1000L,
        indexedAtEpochMs = 2000L,
      ),
      policy = policy,
      nowEpochMs = 3100L,
    )
    val scannedPdfRecord = processor.processFile(
      file = IndexedFileMetadata(
        canonicalPath = scannedPdf.canonicalPath,
        volumeId = "primary",
        displayName = scannedPdf.name,
        mimeType = "application/pdf",
        mediaType = IndexableMediaType.PDF,
        sizeBytes = scannedPdf.length(),
        lastModifiedEpochMs = 1000L,
        indexedAtEpochMs = 2000L,
      ),
      policy = policy,
      nowEpochMs = 3200L,
    )

    assertEquals(OcrReadinessState.READY, englishRecord.status)
    assertEquals(englishExpected, englishRecord.extractedText)
    assertEquals(setOf(OcrScript.LATIN), englishRecord.detectedScripts)

    assertEquals(OcrReadinessState.READY, devanagariRecord.status)
    assertEquals(devanagariExpected, devanagariRecord.extractedText)
    assertEquals(setOf(OcrScript.DEVANAGARI), devanagariRecord.detectedScripts)

    assertEquals(OcrReadinessState.READY, scannedPdfRecord.status)
    assertEquals(scannedPdfExpected, scannedPdfRecord.extractedText)
    assertEquals(setOf(OcrScript.LATIN), scannedPdfRecord.detectedScripts)
    assertEquals(1, scannedPdfRecord.pagesProcessed)
    assertEquals(1, scannedPdfRecord.pagesTotal)
  }
}
