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
    SystemSqlCipherLibraryLoader.load()
    val config = SupportSQLiteOpenHelper.Configuration.builder(context)
      .name(file.absolutePath)
      .callback(object : SupportSQLiteOpenHelper.Callback(1) {
        override fun onCreate(db: SupportSQLiteDatabase) = Unit
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
      })
      .noBackupDirectory(true)
      .build()
    val keyCopy = keyBytes.copyOf()
    val helper = try {
      SupportOpenHelperFactory(keyCopy, null, true).create(config)
    } catch (t: Throwable) {
      Arrays.fill(keyCopy, 0.toByte())
      throw t
    }
    return try {
      val db = helper.readableDatabase
      val integrityOk = db.query("PRAGMA integrity_check").use { c ->
        c.moveToFirst() && c.getString(0) == "ok"
      }
      if (!integrityOk) {
        return SnapshotInspection(integrityOk = false)
      }
      val expectedBlobs = mutableListOf<SnapshotBlobRef>()
      db.query(
        "SELECT id, storage_relative_path, size_bytes, content_sha256 FROM vault_items",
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
      helper.close()
    }
  }
}
