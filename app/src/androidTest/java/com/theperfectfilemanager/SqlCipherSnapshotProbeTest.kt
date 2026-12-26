package com.theperfectfilemanager

import androidx.test.platform.app.InstrumentationRegistry
import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.data.db.EncryptedDatabaseFactory
import com.theperfect.core.data.db.SqlCipherSnapshotProbe
import com.theperfect.core.data.db.ThePerfectDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SqlCipherSnapshotProbeTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  private fun readOnlyUserVersion(file: File, key: ByteArray): Int {
    val database = SQLiteDatabase.openDatabase(
      file.absolutePath,
      key,
      null,
      SQLiteDatabase.OPEN_READONLY,
      null,
    )
    return try {
      assertTrue("snapshot inspection must use a read-only SQLCipher handle", database.isReadOnly)
      database.version
    } finally {
      database.close()
    }
  }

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
      assertEquals(
        "exported snapshot must retain the current Room schema version",
        ThePerfectDatabase.SCHEMA_VERSION,
        readOnlyUserVersion(snapshot, key),
      )

      val inspection = SqlCipherSnapshotProbe.inspect(context, snapshot, key)
      assertTrue("schema-version-6 encrypted snapshot must pass integrity inspection", inspection.integrityOk)
      assertEquals(
        "integrity inspection must not downgrade or otherwise mutate snapshot user_version",
        ThePerfectDatabase.SCHEMA_VERSION,
        readOnlyUserVersion(snapshot, key),
      )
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
