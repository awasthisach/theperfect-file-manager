package com.theperfect.core.ocr

import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * JVM fixture contract tests for known-text English and Devanagari PNG image fixtures.
 *
 * IMPORTANT HONESTY NOTICE (DEVICE-ONLY BOUNDARY):
 * Real ML Kit native inference (`MlKitBundledTextRecognizer` + native `.so` models) cannot execute
 * on a Linux JVM without an Android device/emulator. Therefore, this test verifies:
 * 1. Ground-truth English and Devanagari fixtures load cleanly and render valid PNG files on disk.
 * 2. [OnDeviceOcrProcessor] decodes, merges scripts, and persists expected UTF-8 Latin & Devanagari
 *    text via a fixture-backed fake recognizer.
 * Real ML Kit recognition accuracy on these fixtures remains `DEVICE-ONLY / NOT VERIFIED` until
 * executed on physical Android hardware.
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

  private fun readExpectedFixtureText(resourceName: String): String {
    val stream = javaClass.classLoader?.getResourceAsStream("ocr_fixtures/$resourceName")
    assertNotNull("Expected test fixture resource missing: ocr_fixtures/$resourceName", stream)
    return stream!!.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
  }

  private fun renderPngFixture(
    file: File,
    lines: List<String>,
  ): Pair<Int, Int> {
    System.setProperty("java.awt.headless", "true")
    val width = 480
    val height = 160
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    try {
      graphics.color = Color.WHITE
      graphics.fillRect(0, 0, width, height)
      graphics.color = Color.BLACK
      graphics.font = Font(Font.SANS_SERIF, Font.PLAIN, 24)
      lines.forEachIndexed { idx, line ->
        graphics.drawString(line, 24, 52 + (idx * 44))
      }
    } finally {
      graphics.dispose()
    }
    assertTrue("Failed to write PNG fixture ${file.name}", ImageIO.write(image, "png", file))
    return width to height
  }

  @Test
  fun englishAndDevanagariPngFixtures_validatePngFormatAndPipelineContract_realMlKitIsDeviceOnly() = runTest {
    val englishExpected = readExpectedFixtureText("english_sample.expected.txt")
    val devanagariExpected = readExpectedFixtureText("devanagari_sample.expected.txt")
    assertTrue(OcrScriptMerger.containsLatin(englishExpected))
    assertTrue(OcrScriptMerger.containsDevanagari(devanagariExpected))

    val vaultDir = tempFolder.newFolder("vault")
    val fixturesDir = tempFolder.newFolder("fixtures")
    val englishPng = File(fixturesDir, "english_sample.png")
    val devanagariPng = File(fixturesDir, "devanagari_sample.png")

    renderPngFixture(englishPng, englishExpected.lines())
    renderPngFixture(devanagariPng, devanagariExpected.lines())

    // Verify genuine PNG magic signature and readable raster dimensions via ImageIO.
    val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    for (png in listOf(englishPng, devanagariPng)) {
      val header = png.inputStream().use { it.readNBytes(8) }
      assertArrayEquals("Fixture ${png.name} must have valid PNG magic bytes", pngMagic, header)
      val decoded = ImageIO.read(png)
      assertNotNull("ImageIO must decode ${png.name}", decoded)
      assertEquals(480, decoded.width)
      assertEquals(160, decoded.height)
    }

    val fixtureDecoder = object : OcrPageDecoder {
      override suspend fun decodePages(
        file: File,
        mimeType: String,
        maxPdfPages: Int,
        onPage: suspend (pageIndex: Int, totalPages: Int, page: OcrPageHandle) -> Unit,
      ): Int {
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
        return if (handle.fixturePath == englishPng.canonicalPath) englishExpected else ""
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

    assertEquals(OcrReadinessState.READY, englishRecord.status)
    assertEquals(englishExpected, englishRecord.extractedText)
    assertEquals(setOf(OcrScript.LATIN), englishRecord.detectedScripts)

    assertEquals(OcrReadinessState.READY, devanagariRecord.status)
    assertEquals(devanagariExpected, devanagariRecord.extractedText)
    assertEquals(setOf(OcrScript.DEVANAGARI), devanagariRecord.detectedScripts)
  }
}
