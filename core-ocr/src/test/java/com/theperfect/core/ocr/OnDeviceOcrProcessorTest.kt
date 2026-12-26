package com.theperfect.core.ocr

import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OnDeviceOcrProcessorTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class InMemoryOcrTextStore : OcrTextStore {
    private val map = linkedMapOf<String, OcrTextRecord>()
    private val state = MutableStateFlow<List<OcrTextRecord>>(emptyList())
    val statusTransitions: MutableList<Pair<String, OcrReadinessState>> = mutableListOf()

    override fun observeAllOcrRecords(): Flow<List<OcrTextRecord>> = state

    override suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord? = map[canonicalPath]

    override suspend fun getAllOcrRecords(): List<OcrTextRecord> = map.values.toList()

    override suspend fun upsertOcrRecord(record: OcrTextRecord) {
      map[record.canonicalPath] = record
      statusTransitions.add(record.canonicalPath to record.status)
      state.value = map.values.toList()
    }

    override suspend fun deleteByCanonicalPath(canonicalPath: String) {
      map.remove(canonicalPath)
      state.value = map.values.toList()
    }

    override suspend fun deleteAll() {
      map.clear()
      state.value = emptyList()
    }
  }

  private class FakeScriptRecognizer(
    override val script: OcrScript,
    private val onRecognize: (OcrPageHandle) -> String,
  ) : ScriptTextRecognizer {
    override val isBundledOnDevice: Boolean = true
    var callCount: Int = 0
      private set
    var closed: Boolean = false
      private set

    override suspend fun recognize(page: OcrPageHandle): String {
      callCount++
      return onRecognize(page)
    }

    override fun close() {
      closed = true
    }
  }

  private class FakePageDecoder(
    private val pageCountByMime: Map<String, Int> = mapOf(
      "image/jpeg" to 1,
      "image/png" to 1,
      "image/webp" to 1,
      "application/pdf" to 2,
    ),
    private val failWith: Throwable? = null,
  ) : OcrPageDecoder {
    var decodeCalls: Int = 0
      private set

    override suspend fun decodePages(
      file: File,
      mimeType: String,
      maxPdfPages: Int,
      onPage: suspend (pageIndex: Int, totalPages: Int, page: OcrPageHandle) -> Unit,
    ): Int {
      decodeCalls++
      if (failWith != null) throw failWith
      val total = pageCountByMime[mimeType.lowercase()] ?: 1
      val limit = minOf(total, maxPdfPages)
      for (index in 0 until limit) {
        onPage(index, total, OcrPageHandle.FixturePageHandle(file.canonicalPath, index, 400, 200))
      }
      return total
    }
  }

  @Test
  fun processFile_recordsPendingThenReady_forImageAndMultiPageScannedPdf() = runTest {
    val vaultDir = tempFolder.newFolder("vault")
    val storageDir = tempFolder.newFolder("storage")
    val jpgFile = File(storageDir, "note.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
    val pdfFile = File(storageDir, "scan.pdf").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }

    val store = InMemoryOcrTextStore()
    val decoder = FakePageDecoder()
    val latin = FakeScriptRecognizer(OcrScript.LATIN) { page ->
      val fixture = page as OcrPageHandle.FixturePageHandle
      if (fixture.fixturePath.endsWith(".pdf")) "Page ${fixture.pageIndex + 1} Invoice" else "Receipt 2026"
    }
    val devanagari = FakeScriptRecognizer(OcrScript.DEVANAGARI) { page ->
      val fixture = page as OcrPageHandle.FixturePageHandle
      if (fixture.fixturePath.endsWith(".pdf") && fixture.pageIndex == 1) "रसीद पृष्ठ दो" else ""
    }

    val policy = IndexScanPolicy(vaultRootPaths = setOf(vaultDir.canonicalPath))
    val processor = OnDeviceOcrProcessor(latin, devanagari, decoder, store)

    val jpgMeta = IndexedFileMetadata(
      canonicalPath = jpgFile.canonicalPath,
      volumeId = "primary",
      displayName = jpgFile.name,
      mimeType = "image/jpeg",
      mediaType = IndexableMediaType.IMAGE,
      sizeBytes = jpgFile.length(),
      lastModifiedEpochMs = 1000L,
      indexedAtEpochMs = 2000L,
    )
    val pdfMeta = IndexedFileMetadata(
      canonicalPath = pdfFile.canonicalPath,
      volumeId = "primary",
      displayName = pdfFile.name,
      mimeType = "application/pdf",
      mediaType = IndexableMediaType.PDF,
      sizeBytes = pdfFile.length(),
      lastModifiedEpochMs = 1500L,
      indexedAtEpochMs = 2000L,
    )

    val jpgRecord = processor.processFile(jpgMeta, policy, nowEpochMs = 3000L)
    val pdfRecord = processor.processFile(pdfMeta, policy, nowEpochMs = 3100L)

    assertEquals(OcrReadinessState.READY, jpgRecord.status)
    assertEquals("Receipt 2026", jpgRecord.extractedText)
    assertEquals(setOf(OcrScript.LATIN), jpgRecord.detectedScripts)
    assertEquals(1, jpgRecord.pagesProcessed)
    assertEquals(1, jpgRecord.pagesTotal)
    assertNull(jpgRecord.errorCode)

    assertEquals(OcrReadinessState.READY, pdfRecord.status)
    assertTrue(pdfRecord.extractedText.contains("Page 1 Invoice"))
    assertTrue(pdfRecord.extractedText.contains("रसीद पृष्ठ दो"))
    assertTrue(pdfRecord.extractedText.contains("Page 2 Invoice"))
    assertEquals(setOf(OcrScript.LATIN, OcrScript.DEVANAGARI), pdfRecord.detectedScripts)
    assertEquals(2, pdfRecord.pagesProcessed)
    assertEquals(2, pdfRecord.pagesTotal)

    // Verify honest lifecycle: PENDING was persisted before READY for both files.
    assertEquals(
      listOf(
        jpgFile.canonicalPath to OcrReadinessState.PENDING,
        jpgFile.canonicalPath to OcrReadinessState.READY,
        pdfFile.canonicalPath to OcrReadinessState.PENDING,
        pdfFile.canonicalPath to OcrReadinessState.READY,
      ),
      store.statusTransitions,
    )

    processor.close()
    assertTrue(latin.closed)
    assertTrue(devanagari.closed)
  }

  @Test
  fun processFile_enforces50MbSizeCapAndUnsupportedTypes_withoutInvokingOcrEngine() = runTest {
    val vaultDir = tempFolder.newFolder("vault")
    val storageDir = tempFolder.newFolder("storage")
    val hugeImage = File(storageDir, "huge.png").apply { writeBytes(byteArrayOf(1, 2)) }
    val plainTxt = File(storageDir, "notes.txt").apply { writeText("plain") }

    val store = InMemoryOcrTextStore()
    val decoder = FakePageDecoder()
    val latin = FakeScriptRecognizer(OcrScript.LATIN) { "should never run" }
    val devanagari = FakeScriptRecognizer(OcrScript.DEVANAGARI) { "should never run" }
    val policy = IndexScanPolicy(vaultRootPaths = setOf(vaultDir.canonicalPath))
    val processor = OnDeviceOcrProcessor(latin, devanagari, decoder, store)

    val hugeMeta = IndexedFileMetadata(
      canonicalPath = hugeImage.canonicalPath,
      volumeId = "primary",
      displayName = hugeImage.name,
      mimeType = "image/png",
      mediaType = IndexableMediaType.IMAGE,
      sizeBytes = IndexScanPolicy.DEFAULT_MAX_FILE_SIZE_BYTES + 1L,
      lastModifiedEpochMs = 1000L,
      indexedAtEpochMs = 2000L,
    )
    val txtMeta = IndexedFileMetadata(
      canonicalPath = plainTxt.canonicalPath,
      volumeId = "primary",
      displayName = plainTxt.name,
      mimeType = "text/plain",
      mediaType = IndexableMediaType.TEXT,
      sizeBytes = plainTxt.length(),
      lastModifiedEpochMs = 1000L,
      indexedAtEpochMs = 2000L,
    )

    val hugeResult = processor.processFile(hugeMeta, policy, nowEpochMs = 4000L)
    val txtResult = processor.processFile(txtMeta, policy, nowEpochMs = 4100L)

    assertEquals(OcrReadinessState.NOT_SUPPORTED, hugeResult.status)
    assertEquals(OcrErrorCodes.EXCEEDS_SIZE_LIMIT, hugeResult.errorCode)
    assertEquals(OcrReadinessState.NOT_SUPPORTED, txtResult.status)
    assertEquals(OcrErrorCodes.UNSUPPORTED_MEDIA_TYPE, txtResult.errorCode)
    assertEquals("Decoder must never run for oversized or unsupported files", 0, decoder.decodeCalls)
    assertEquals(0, latin.callCount)
    assertEquals(0, devanagari.callCount)
  }

  @Test
  fun processFile_unconditionallyRejectsVaultPathsDbFilesAndVaultSymlinks() = runTest {
    val vaultDir = tempFolder.newFolder("vault")
    val storageDir = tempFolder.newFolder("storage")
    val vaultImage = File(vaultDir, "secret.png").apply { writeBytes(byteArrayOf(9, 9)) }
    val dbWalFile = File(storageDir, "the_perfect_vault.db-wal").apply { writeBytes(byteArrayOf(1)) }
    val symlinkPath = File(storageDir, "link_to_vault.png").toPath()
    Files.createSymbolicLink(symlinkPath, vaultImage.toPath())

    val store = InMemoryOcrTextStore()
    val decoder = FakePageDecoder()
    val latin = FakeScriptRecognizer(OcrScript.LATIN) { "never" }
    val devanagari = FakeScriptRecognizer(OcrScript.DEVANAGARI) { "never" }
    val policy = IndexScanPolicy(vaultRootPaths = setOf(vaultDir.canonicalPath))
    val processor = OnDeviceOcrProcessor(latin, devanagari, decoder, store)

    val targets = listOf(vaultImage.canonicalPath, dbWalFile.canonicalPath, symlinkPath.toFile().absolutePath)
    for (path in targets) {
      val meta = IndexedFileMetadata(
        canonicalPath = path,
        volumeId = "primary",
        displayName = File(path).name,
        mimeType = "image/png",
        mediaType = IndexableMediaType.IMAGE,
        sizeBytes = 2L,
        lastModifiedEpochMs = 1000L,
        indexedAtEpochMs = 2000L,
      )
      val result = processor.processFile(meta, policy, nowEpochMs = 5000L)
      assertEquals(OcrReadinessState.FAILED, result.status)
      assertEquals(OcrErrorCodes.VAULT_PATH_FORBIDDEN, result.errorCode)
    }

    assertEquals(0, decoder.decodeCalls)
    assertEquals(0, latin.callCount)
    assertEquals(0, devanagari.callCount)
    assertTrue("Vault rejections must never be persisted to ocr_text_entries", store.getAllOcrRecords().isEmpty())
  }

  @Test
  fun processFile_handlesEngineFailureCancellationAndCoverageSummaryHonestly() = runTest {
    val vaultDir = tempFolder.newFolder("vault")
    val storageDir = tempFolder.newFolder("storage")
    val badWebp = File(storageDir, "corrupt.webp").apply { writeBytes(byteArrayOf(0, 1)) }
    val cancelPng = File(storageDir, "cancel.png").apply { writeBytes(byteArrayOf(2, 3)) }
    val missingJpg = File(storageDir, "missing.jpg")

    val store = InMemoryOcrTextStore()
    val policy = IndexScanPolicy(vaultRootPaths = setOf(vaultDir.canonicalPath))

    // 1. Engine runtime exception -> FAILED with safe error code.
    val failingProcessor = OnDeviceOcrProcessor(
      latinRecognizer = FakeScriptRecognizer(OcrScript.LATIN) { throw IllegalStateException("Simulated ML error") },
      devanagariRecognizer = FakeScriptRecognizer(OcrScript.DEVANAGARI) { "" },
      pageDecoder = FakePageDecoder(),
      ocrTextStore = store,
    )
    val badMeta = IndexedFileMetadata(
      canonicalPath = badWebp.canonicalPath,
      volumeId = "primary",
      displayName = badWebp.name,
      mimeType = "image/webp",
      mediaType = IndexableMediaType.IMAGE,
      sizeBytes = badWebp.length(),
      lastModifiedEpochMs = 1000L,
      indexedAtEpochMs = 2000L,
    )
    val failedResult = failingProcessor.processFile(badMeta, policy, nowEpochMs = 6000L)
    assertEquals(OcrReadinessState.FAILED, failedResult.status)
    assertEquals(OcrErrorCodes.OCR_ENGINE_FAILED, failedResult.errorCode)
    assertFalse("Error code must not leak file path", failedResult.errorCode!!.contains(storageDir.name))

    // 2. Missing file -> FAILED with FILE_NOT_FOUND.
    val missingMeta = IndexedFileMetadata(
      canonicalPath = missingJpg.absolutePath,
      volumeId = "primary",
      displayName = missingJpg.name,
      mimeType = "image/jpeg",
      mediaType = IndexableMediaType.IMAGE,
      sizeBytes = 10L,
      lastModifiedEpochMs = 1000L,
      indexedAtEpochMs = 2000L,
    )
    val missingResult = failingProcessor.processFile(missingMeta, policy, nowEpochMs = 6100L)
    assertEquals(OcrReadinessState.FAILED, missingResult.status)
    assertEquals(OcrErrorCodes.FILE_NOT_FOUND, missingResult.errorCode)

    // 3. CancellationException must propagate without being swallowed as FAILED, leaving PENDING.
    val cancellingProcessor = OnDeviceOcrProcessor(
      latinRecognizer = FakeScriptRecognizer(OcrScript.LATIN) { throw CancellationException("User paused") },
      devanagariRecognizer = FakeScriptRecognizer(OcrScript.DEVANAGARI) { "" },
      pageDecoder = FakePageDecoder(),
      ocrTextStore = store,
    )
    val cancelMeta = IndexedFileMetadata(
      canonicalPath = cancelPng.canonicalPath,
      volumeId = "primary",
      displayName = cancelPng.name,
      mimeType = "image/png",
      mediaType = IndexableMediaType.IMAGE,
      sizeBytes = cancelPng.length(),
      lastModifiedEpochMs = 1000L,
      indexedAtEpochMs = 2000L,
    )
    var sawCancellation = false
    try {
      cancellingProcessor.processFile(cancelMeta, policy, nowEpochMs = 6200L)
    } catch (_: CancellationException) {
      sawCancellation = true
    }
    assertTrue("CancellationException must propagate", sawCancellation)
    assertEquals(OcrReadinessState.PENDING, store.getOcrRecord(cancelPng.canonicalPath)?.status)

    // 4. Honest coverage summary across indexed files.
    val summary = failingProcessor.summarizeCoverage(
      indexedFiles = listOf(badMeta, missingMeta, cancelMeta),
      ocrRecords = store.getAllOcrRecords(),
    )
    assertEquals(3, summary.totalFiles)
    assertEquals(0, summary.readyCount)
    assertEquals(1, summary.pendingCount)
    assertEquals(2, summary.failedCount)
    assertEquals(0, summary.notSupportedCount)
  }

  @Test
  fun scriptMergerAndDecoderHelpers_handleLatinDevanagariAndBoundsDeterministically() {
    val pureEn = OcrScriptMerger.merge(latinRaw = "Hello World", devanagariRaw = "Hello World")
    assertEquals("Hello World", pureEn.text)
    assertEquals(setOf(OcrScript.LATIN), pureEn.detectedScripts)

    val pureHi = OcrScriptMerger.merge(latinRaw = "", devanagariRaw = "नमस्ते भारत")
    assertEquals("नमस्ते भारत", pureHi.text)
    assertEquals(setOf(OcrScript.DEVANAGARI), pureHi.detectedScripts)

    val bilingual = OcrScriptMerger.merge(
      latinRaw = "Invoice 4200\nPaid",
      devanagariRaw = "रसीद संख्या 108\nInvoice 4200",
    )
    assertEquals("रसीद संख्या 108\nInvoice 4200\nPaid", bilingual.text)
    assertEquals(setOf(OcrScript.DEVANAGARI, OcrScript.LATIN), bilingual.detectedScripts)

    assertEquals(1, AndroidOcrPageDecoder.computeSampleSize(1200, 800, 2048))
    assertEquals(2, AndroidOcrPageDecoder.computeSampleSize(4096, 3072, 2048))
    val (pdfW, pdfH) = AndroidOcrPageDecoder.computePdfTargetDimensions(600, 800, 1600)
    assertEquals(1200, pdfW)
    assertEquals(1600, pdfH)
  }

  @Test
  fun processFile_runsBlockingDecodeAndFileChecksOffCallerThread() {
    val callerThreadName = "test-caller-main-thread"
    val callerDispatcher = Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, callerThreadName)
    }.asCoroutineDispatcher()

    try {
      val vaultDir = tempFolder.newFolder("vault_thread_test")
      val storageDir = tempFolder.newFolder("storage_thread_test")
      val imageFile = File(storageDir, "sample.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

      val callerThread = AtomicReference<Thread?>(null)
      val decoderThread = AtomicReference<Thread?>(null)
      val store = InMemoryOcrTextStore()
      val recordingDecoder = object : OcrPageDecoder {
        override suspend fun decodePages(
          file: File,
          mimeType: String,
          maxPdfPages: Int,
          onPage: suspend (pageIndex: Int, totalPages: Int, page: OcrPageHandle) -> Unit,
        ): Int {
          decoderThread.set(Thread.currentThread())
          onPage(0, 1, OcrPageHandle.FixturePageHandle(file.canonicalPath, 0, 400, 200))
          return 1
        }
      }
      val processor = OnDeviceOcrProcessor(
        latinRecognizer = FakeScriptRecognizer(OcrScript.LATIN) { "Invoice 42" },
        devanagariRecognizer = FakeScriptRecognizer(OcrScript.DEVANAGARI) { "" },
        pageDecoder = recordingDecoder,
        ocrTextStore = store,
      )
      val policy = IndexScanPolicy(vaultRootPaths = setOf(vaultDir.canonicalPath))
      val meta = IndexedFileMetadata(
        canonicalPath = imageFile.canonicalPath,
        volumeId = "primary",
        displayName = imageFile.name,
        mimeType = "image/jpeg",
        mediaType = IndexableMediaType.IMAGE,
        sizeBytes = imageFile.length(),
        lastModifiedEpochMs = 1000L,
        indexedAtEpochMs = 2000L,
      )

      val result = runBlocking(callerDispatcher) {
        callerThread.set(Thread.currentThread())
        assertTrue(
          "Test must start on the named caller dispatcher thread",
          Thread.currentThread().name.startsWith(callerThreadName),
        )
        processor.processFile(meta, policy, nowEpochMs = 9000L)
      }

      assertEquals(OcrReadinessState.READY, result.status)
      assertNotNull("Page decoder must have executed", decoderThread.get())
      assertNotEquals(
        "Blocking OCR decode must not execute on the caller dispatcher thread",
        callerThread.get(),
        decoderThread.get(),
      )
      assertFalse(
        "Decoder thread name must not match caller thread prefix: ${decoderThread.get()?.name}",
        decoderThread.get()!!.name.startsWith(callerThreadName),
      )
    } finally {
      callerDispatcher.close()
    }
  }

  @Test
  fun pageLease_defersRecycleUntilAllRetainersRelease() {
    var recycleCalls = 0
    val lease = PageLease { recycleCalls += 1 }
    assertTrue(lease.retain())
    // Decoder releases early (e.g., coroutine cancellation).
    lease.release()
    assertEquals("Must not recycle while ML Kit task still holds a lease", 0, recycleCalls)
    // Async ML Kit task completes later.
    lease.release()
    assertEquals("Must recycle once final retainer releases", 1, recycleCalls)
    assertFalse("Must not allow retain after final release", lease.retain())
  }

  @Test
  fun computeSampleSize_preventsTwoXOvershoot() {
    assertEquals(2, AndroidOcrPageDecoder.computeSampleSize(4095, 4095, 2048))
    assertEquals(2, AndroidOcrPageDecoder.computeSampleSize(4096, 3072, 2048))
    assertEquals(4, AndroidOcrPageDecoder.computeSampleSize(4097, 1000, 2048))
    assertEquals(1, AndroidOcrPageDecoder.computeSampleSize(2048, 2048, 2048))
  }
}
