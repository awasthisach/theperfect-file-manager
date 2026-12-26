package com.theperfect.core.data.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import java.io.File
import java.util.Arrays
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/** Expected blob metadata read from a verified backup snapshot for AEAD authentication. */
data class SnapshotBlobRef(
  val id: String,
  val storageRelativePath: String,
  val sizeBytes: Long,
  val contentSha256: String,
)

/** Result of opening a backup snapshot read-only with SQLCipher. */
data class SnapshotInspection(
  val integrityOk: Boolean,
  val expectedBlobs: List<SnapshotBlobRef> = emptyList(),
)

/** Backup snapshot को app की उसी key-mode से read-only खोलकर integrity_check और vault_items जाँचता है। live DB नहीं छूता। */
object SqlCipherSnapshotProbe {
  fun passes(context: Context, file: File, keyBytes: ByteArray): Boolean =
    inspect(context, file, keyBytes).integrityOk

  fun inspect(context: Context, file: File, keyBytes: ByteArray): SnapshotInspection {
    require(keyBytes.size >= DatabaseKeyMaterial.MIN_KEY_BYTES) {
      "Snapshot encryption key is too short."
    }
    SystemSqlCipherLibraryLoader.load()
    val keyCopy = keyBytes.copyOf()
    var db: net.zetetic.database.sqlcipher.SQLiteDatabase? = null
    return try {
      // Open the archive snapshot directly: SupportSQLiteOpenHelper invokes Room-style
      // version callbacks and may attempt an upgrade/downgrade. Inspection must never mutate it.
      db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
        file.absolutePath,
        keyCopy,
        null,
        net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY,
        null,
      )
      val schemaVersion = db.version
      if (schemaVersion !in 1..ThePerfectDatabase.SCHEMA_VERSION) {
        return SnapshotInspection(integrityOk = false)
      }
      val integrityOk = db.rawQuery("PRAGMA integrity_check", null).use { cursor ->
        cursor.moveToFirst() && cursor.getString(0) == "ok" && !cursor.moveToNext()
      }
      if (!integrityOk) return SnapshotInspection(integrityOk = false)

      val expectedBlobs = mutableListOf<SnapshotBlobRef>()
      db.rawQuery(
        "SELECT id, storage_relative_path, size_bytes, content_sha256 FROM vault_items",
        null,
      ).use { cursor ->
        while (cursor.moveToNext()) {
          expectedBlobs += SnapshotBlobRef(
            id = cursor.getString(0),
            storageRelativePath = cursor.getString(1),
            sizeBytes = cursor.getLong(2),
            contentSha256 = cursor.getString(3),
          )
        }
      }
      SnapshotInspection(integrityOk = true, expectedBlobs = expectedBlobs)
    } catch (_: RuntimeException) {
      SnapshotInspection(integrityOk = false)
    } finally {
      try {
        db?.close()
      } finally {
        Arrays.fill(keyCopy, 0.toByte())
      }
    }
  }
}
