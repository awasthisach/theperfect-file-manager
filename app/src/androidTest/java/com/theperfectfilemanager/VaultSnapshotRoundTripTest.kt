package com.theperfectfilemanager

import androidx.test.platform.app.InstrumentationRegistry
import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.data.db.EncryptedDatabaseFactory
import com.theperfect.core.data.db.ThePerfectDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VaultSnapshotRoundTripTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val snapshotFile = File(context.cacheDir, "vault_snapshot_roundtrip.db")
  private val rightKey = ByteArray(32) { (it + 1).toByte() }
  private val wrongKey = ByteArray(32) { (it + 101).toByte() }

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
  fun exportedSnapshot_isEncrypted_andReopensWithSameKeyOnly() = runBlocking {
    val factory = EncryptedDatabaseFactory()

    factory.openSession(context, DatabaseKeyMaterial.fromBytes(rightKey)).use { session ->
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
      session.fileInventoryStore.getAllIndexedFiles()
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
