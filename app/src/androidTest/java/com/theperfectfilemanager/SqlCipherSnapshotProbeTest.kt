package com.theperfectfilemanager

import androidx.test.platform.app.InstrumentationRegistry
import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.data.db.EncryptedDatabaseFactory
import com.theperfect.core.data.db.SqlCipherSnapshotProbe
import com.theperfect.core.data.db.ThePerfectDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class SqlCipherSnapshotProbeTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun schemaSixSnapshot_isInspectedWithoutMutation() = runBlocking {
    val snapshot = File(context.cacheDir, "snapshot-probe-schema-six.db")
    val key = ByteArray(32) { (it + 1).toByte() }
    try {
      listOf(snapshot, File("${snapshot.path}-wal"), File("${snapshot.path}-shm"), File("${snapshot.path}-journal"))
        .forEach { it.delete() }
      context.deleteDatabase(ThePerfectDatabase.DATABASE_NAME)

      EncryptedDatabaseFactory().openSession(
        context,
        DatabaseKeyMaterial.fromBytes(key),
      ).use { session ->
        session.exportEncryptedSnapshot(snapshot, key)
      }

      assertTrue("fixture must be a non-empty encrypted snapshot", snapshot.isFile && snapshot.length() > 0L)
      val inspection = SqlCipherSnapshotProbe.inspect(context, snapshot, key)
      assertTrue("schema-version-6 encrypted snapshot must pass read-only integrity inspection", inspection.integrityOk)
    } finally {
      snapshot.delete()
      File("${snapshot.path}-wal").delete()
      File("${snapshot.path}-shm").delete()
      File("${snapshot.path}-journal").delete()
      context.deleteDatabase(ThePerfectDatabase.DATABASE_NAME)
      key.fill(0)
    }
  }
}
