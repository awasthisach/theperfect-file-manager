package com.theperfectfilemanager

import androidx.test.platform.app.InstrumentationRegistry
import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.data.db.EncryptedDatabaseFactory
import com.theperfect.core.data.db.ThePerfectDatabase
import com.theperfect.core.data.entity.IndexedFileEntity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VaultSnapshotRoundTripTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val snapshotFile = File(context.cacheDir, "vault_snapshot_roundtrip.db")
  private val rightKey = ByteArray(32) { (it + 1).toByte() }
  private val wrongKey = ByteArray(32) { (it + 101).toByte() }
  private val samplePath = "/storage/emulated/0/Documents/snapshot-check.txt"

  @Before
  fun setUp() {
    context.deleteDatabase(ThePerfectDatabase.DATABASE_NAME)
    snapshotFile.delete()
  }

  @After
  fun tearDown() {
    context.deleteDatabase(ThePerfectDatabase.DATABASE_NAME)
    snapshotFile.delete()
  }

  @Test
  fun exportedSnapshot_keepsRows_isEncrypted_andRejectsWrongKey() = runBlocking {
    val factory = EncryptedDatabaseFactory()

    factory.openSession(context, DatabaseKeyMaterial.fromBytes(rightKey)).use { session ->
      val writer = factory.create(context, DatabaseKeyMaterial.fromBytes(rightKey))
      try {
        writer.indexedFileDao().upsert(
          IndexedFileEntity(
            canonicalPath = samplePath,
            volumeId = "primary",
            displayName = "snapshot-check.txt",
            mimeType = "text/plain",
            mediaType = "document",
            sizeBytes = 42L,
            lastModifiedEpochMs = 1_000L,
            indexedAtEpochMs = 2_000L,
          ),
        )
      } finally {
        writer.close()
      }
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
}
