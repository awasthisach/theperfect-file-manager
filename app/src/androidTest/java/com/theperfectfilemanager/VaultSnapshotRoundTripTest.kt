package com.theperfectfilemanager

import androidx.test.platform.app.InstrumentationRegistry
import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.data.db.EncryptedDatabaseFactory
import com.theperfect.core.data.db.SqlCipherSnapshotProbe
import com.theperfect.core.data.db.ThePerfectDatabase
import com.theperfect.core.model.VaultFolder
import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.OcrReadinessState
import com.theperfect.core.model.search.OcrScript
import com.theperfect.core.model.search.OcrTextRecord
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VaultSnapshotRoundTripTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val snapshotFile = File(context.cacheDir, "vault_snapshot_roundtrip.db")
  private val ocrSnapshotFile = File(context.cacheDir, "vault_ocr_snapshot_roundtrip.db")
  private val probeSnapshotFile = File(context.cacheDir, "vault_probe_snapshot_roundtrip.db")
  private val rightKey = ByteArray(32) { (it + 1).toByte() }
  private val wrongKey = ByteArray(32) { (it + 101).toByte() }
  private val samplePath = "/storage/emulated/0/Documents/snapshot-check.txt"

  private fun deleteDbWithSidecars(file: File) {
    file.delete()
    File("${file.path}-wal").delete()
    File("${file.path}-shm").delete()
    File("${file.path}-journal").delete()
  }

  @Before
  fun setUp() {
    context.deleteDatabase(ThePerfectDatabase.DATABASE_NAME)
    deleteDbWithSidecars(snapshotFile)
    deleteDbWithSidecars(ocrSnapshotFile)
    deleteDbWithSidecars(probeSnapshotFile)
  }

  @After
  fun tearDown() {
    context.deleteDatabase(ThePerfectDatabase.DATABASE_NAME)
    deleteDbWithSidecars(snapshotFile)
    deleteDbWithSidecars(ocrSnapshotFile)
    deleteDbWithSidecars(probeSnapshotFile)
  }

  @Test
  fun exportedSnapshot_keepsRows_isEncrypted_andRejectsWrongKey() = runBlocking {
    val factory = EncryptedDatabaseFactory()

    factory.openSession(context, DatabaseKeyMaterial.fromBytes(rightKey)).use { session ->
      session.fileInventoryStore.upsertFile(
        IndexedFileMetadata(
          canonicalPath = samplePath,
          volumeId = "primary",
          displayName = "snapshot-check.txt",
          mimeType = "text/plain",
          mediaType = IndexableMediaType.DOCUMENT,
          sizeBytes = 42L,
          lastModifiedEpochMs = 1_000L,
          indexedAtEpochMs = 2_000L,
        ),
      )
      session.exportEncryptedSnapshot(snapshotFile, rightKey)
    }

    assertTrue("snapshot must exist and be non-empty", snapshotFile.length() > 0)
    val header = snapshotFile.inputStream().use { input -> ByteArray(16).also { input.read(it) } }
    assertFalse(
      "snapshot must not be plaintext SQLite",
      String(header, Charsets.ISO_8859_1) == "SQLite format 3\u0000",
    )

    context.deleteDatabase(ThePerfectDatabase.DATABASE_NAME)
    snapshotFile.copyTo(context.getDatabasePath(ThePerfectDatabase.DATABASE_NAME), overwrite = true)

    factory.openSession(context, DatabaseKeyMaterial.fromBytes(rightKey)).use { session ->
      val rows = session.fileInventoryStore.getAllIndexedFiles()
      assertEquals("snapshot must contain the exported row", 1, rows.size)
      assertEquals(samplePath, rows[0].canonicalPath)
    }

    var wrongKeyRejected = false
    try {
      factory.openSession(context, DatabaseKeyMaterial.fromBytes(wrongKey)).use { session ->
        session.fileInventoryStore.getAllIndexedFiles()
      }
    } catch (e: Exception) {
      wrongKeyRejected = true
    }
    assertTrue("snapshot must not open with a wrong key", wrongKeyRejected)
  }

  @Test
  fun ocrTextRecord_roundTripsInEncryptedSnapshot_hidesPlaintext_andRejectsWrongKey() = runBlocking {
    val factory = EncryptedDatabaseFactory()
    val ocrPath = "/storage/emulated/0/Documents/sec-e-ocr-check.pdf"
    val latinSentinel = "SENTINEL_OCR_LATIN_9831"
    val devanagariSentinel = "गोपनीय_रसीद_4421"
    val expectedText = "$latinSentinel $devanagariSentinel"
    val expectedScripts = setOf(OcrScript.LATIN, OcrScript.DEVANAGARI)

    factory.openSession(context, DatabaseKeyMaterial.fromBytes(rightKey)).use { session ->
      session.fileInventoryStore.upsertFile(
        IndexedFileMetadata(
          canonicalPath = ocrPath,
          volumeId = "primary",
          displayName = "sec-e-ocr-check.pdf",
          mimeType = "application/pdf",
          mediaType = IndexableMediaType.PDF,
          sizeBytes = 1_024L,
          lastModifiedEpochMs = 3_000L,
          indexedAtEpochMs = 4_000L,
        ),
      )
      session.ocrTextStore.upsertOcrRecord(
        OcrTextRecord(
          canonicalPath = ocrPath,
          sourceSizeBytes = 1_024L,
          sourceLastModifiedEpochMs = 3_000L,
          status = OcrReadinessState.READY,
          extractedText = expectedText,
          detectedScripts = expectedScripts,
          pagesProcessed = 2,
          pagesTotal = 2,
          errorCode = null,
          updatedAtEpochMs = 5_000L,
        ),
      )
      session.exportEncryptedSnapshot(ocrSnapshotFile, rightKey)
    }

    assertTrue("OCR snapshot must exist and be non-empty", ocrSnapshotFile.length() > 0)
    val rawBytes = ocrSnapshotFile.readBytes()
    val header = rawBytes.copyOf(16)
    assertFalse(
      "OCR snapshot must not be plaintext SQLite",
      String(header, Charsets.ISO_8859_1) == "SQLite format 3\u0000",
    )
    val rawUtf8 = String(rawBytes, Charsets.UTF_8)
    assertFalse("snapshot must not expose Latin OCR text in plaintext", rawUtf8.contains(latinSentinel))
    assertFalse("snapshot must not expose Devanagari OCR text in plaintext", rawUtf8.contains(devanagariSentinel))
    assertFalse("snapshot must not expose canonical path in plaintext", rawUtf8.contains("sec-e-ocr-check.pdf"))

    context.deleteDatabase(ThePerfectDatabase.DATABASE_NAME)
    ocrSnapshotFile.copyTo(context.getDatabasePath(ThePerfectDatabase.DATABASE_NAME), overwrite = true)

    factory.openSession(context, DatabaseKeyMaterial.fromBytes(rightKey)).use { session ->
      val record = session.ocrTextStore.getOcrRecord(ocrPath)
      assertNotNull("exported snapshot must retain the OcrTextRecord", record)
      assertEquals(expectedText, record!!.extractedText)
      assertEquals(OcrReadinessState.READY, record.status)
      assertEquals(expectedScripts, record.detectedScripts)
      assertEquals(2, record.pagesProcessed)
      assertEquals(2, record.pagesTotal)

      val searchHits = session.ocrTextStore.searchReadyByExtractedText("9831", limit = 10)
      assertEquals("encrypted OCR search must return the persisted record", 1, searchHits.size)
      assertEquals(ocrPath, searchHits[0].canonicalPath)
    }

    val wrongKeyHex = wrongKey.joinToString(separator = "") { "%02x".format(it) }
    var wrongKeyRejected = false
    try {
      factory.openSession(context, DatabaseKeyMaterial.fromBytes(wrongKey)).use { session ->
        session.ocrTextStore.getAllOcrRecords()
      }
    } catch (e: Exception) {
      wrongKeyRejected = true
      assertFalse(
        "wrong-key exception must not leak raw key hex",
        e.message.orEmpty().contains(wrongKeyHex, ignoreCase = true),
      )
    }
    assertTrue("OCR snapshot must not open with a wrong key", wrongKeyRejected)
  }

  @Test
  fun exportedSnapshot_repeatedAfterWrites_succeedsWithoutWalReconfigureFailure() = runBlocking {
    val factory = EncryptedDatabaseFactory()
    for (i in 1..5) {
      val snapshotOut = File(context.cacheDir, "vault_repeat_snapshot_$i.db")
      deleteDbWithSidecars(snapshotOut)
      context.deleteDatabase(ThePerfectDatabase.DATABASE_NAME)
      try {
        val docPath = "/storage/emulated/0/Documents/repeat-$i.pdf"
        factory.openSession(context, DatabaseKeyMaterial.fromBytes(rightKey)).use { session ->
          session.fileInventoryStore.upsertFile(
            IndexedFileMetadata(
              canonicalPath = docPath,
              volumeId = "primary",
              displayName = "repeat-$i.pdf",
              mimeType = "application/pdf",
              mediaType = IndexableMediaType.PDF,
              sizeBytes = 128L,
              lastModifiedEpochMs = 1_000L,
              indexedAtEpochMs = 2_000L,
            ),
          )
          session.ocrTextStore.upsertOcrRecord(
            OcrTextRecord(
              canonicalPath = docPath,
              sourceSizeBytes = 128L,
              sourceLastModifiedEpochMs = 1_000L,
              status = OcrReadinessState.READY,
              extractedText = "REPEAT_$i",
              detectedScripts = setOf(OcrScript.LATIN),
              pagesProcessed = 1,
              pagesTotal = 1,
              errorCode = null,
              updatedAtEpochMs = 3_000L,
            ),
          )
          session.exportEncryptedSnapshot(snapshotOut, rightKey)
        }
        assertTrue("Iteration $i snapshot must be non-empty", snapshotOut.length() > 0)
      } finally {
        deleteDbWithSidecars(snapshotOut)
      }
    }
  }

  @Test
  fun sqlCipherSnapshotProbe_inspectsRealV6Snapshot_readOnly_andRejectsWrongKey() = runBlocking {
    val factory = EncryptedDatabaseFactory()
    val folder = VaultFolder(
      id = "folder-probe",
      name = "Probe Folder",
      parentId = null,
      createdAtEpochMs = 1_000L,
      updatedAtEpochMs = 1_000L,
    )
    val item = VaultItemRecord(
      id = "item-probe-1",
      folderId = folder.id,
      displayName = "note.txt",
      mimeType = "text/plain",
      sizeBytes = 64L,
      contentSha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
      storageRelativePath = "item-probe-1.blob",
      createdAtEpochMs = 1_100L,
      updatedAtEpochMs = 1_100L,
    )

    factory.openSession(context, DatabaseKeyMaterial.fromBytes(rightKey)).use { session ->
      session.catalogRepository.upsertFolder(folder)
      session.catalogRepository.upsertItem(item)
      session.exportEncryptedSnapshot(probeSnapshotFile, rightKey)
    }

    val inspection = SqlCipherSnapshotProbe.inspect(context, probeSnapshotFile, rightKey)
    assertTrue("Probe must accept a valid v6 encrypted snapshot", inspection.integrityOk)
    assertEquals(
      "Probe must report schema version without downgrading",
      ThePerfectDatabase.SCHEMA_VERSION,
      inspection.schemaVersion,
    )
    assertEquals(1, inspection.expectedBlobs.size)
    assertEquals(item.id, inspection.expectedBlobs[0].id)
    assertEquals(item.storageRelativePath, inspection.expectedBlobs[0].storageRelativePath)
    assertEquals(item.sizeBytes, inspection.expectedBlobs[0].sizeBytes)
    assertEquals(item.contentSha256, inspection.expectedBlobs[0].contentSha256)

    assertFalse(
      "Probe must reject wrong key",
      SqlCipherSnapshotProbe.passes(context, probeSnapshotFile, wrongKey),
    )

    // Ensure probe did not alter user_version or corrupt the snapshot for Room restore.
    val secondInspection = SqlCipherSnapshotProbe.inspect(context, probeSnapshotFile, rightKey)
    assertTrue(secondInspection.integrityOk)
    assertEquals(ThePerfectDatabase.SCHEMA_VERSION, secondInspection.schemaVersion)

    context.deleteDatabase(ThePerfectDatabase.DATABASE_NAME)
    probeSnapshotFile.copyTo(context.getDatabasePath(ThePerfectDatabase.DATABASE_NAME), overwrite = true)
    factory.openSession(context, DatabaseKeyMaterial.fromBytes(rightKey)).use { session ->
      val restoredItems = session.catalogRepository.observeItemsInFolder(folder.id, includeTrashed = true).first()
      assertEquals("Restored v6 snapshot must still open in Room", 1, restoredItems.size)
      assertEquals(item.id, restoredItems[0].id)
    }
  }
}
