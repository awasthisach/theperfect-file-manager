package com.theperfect.core.data.db

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Arrays
import net.zetetic.database.sqlcipher.SQLiteDatabase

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
  val schemaVersion: Int? = null,
)

/**
 * Opens a backup snapshot strictly read-only via SQLCipher (without touching `user_version` or
 * triggering `SupportSQLiteOpenHelper` downgrade/upgrade callbacks) and verifies schema version,
 * `PRAGMA integrity_check`, and `vault_items` metadata. Never touches the live database.
 */
object SqlCipherSnapshotProbe {
  private const val MAX_EXPECTED_BLOBS: Int = 100_000

  fun passes(context: Context, file: File, keyBytes: ByteArray): Boolean =
    inspect(context, file, keyBytes).integrityOk

  fun inspect(
    @Suppress("UNUSED_PARAMETER") context: Context,
    file: File,
    keyBytes: ByteArray,
  ): SnapshotInspection {
    if (keyBytes.size < DatabaseKeyMaterial.MIN_KEY_BYTES || keyBytes.all { it == 0.toByte() }) {
      return SnapshotInspection(integrityOk = false)
    }
    if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
      return SnapshotInspection(integrityOk = false)
    }
    SystemSqlCipherLibraryLoader.load()
    val keyCopy = keyBytes.copyOf()
    var db: SQLiteDatabase? = null
    return try {
      db = SQLiteDatabase.openDatabase(
        file.absolutePath,
        keyCopy,
        null,
        SQLiteDatabase.OPEN_READONLY,
        null,
      )
      val schemaVersion = db.version
      if (schemaVersion !in 1..ThePerfectDatabase.SCHEMA_VERSION) {
        return SnapshotInspection(integrityOk = false, schemaVersion = schemaVersion)
      }
      val integrityOk = db.rawQuery("PRAGMA integrity_check", null).use { c ->
        c.count == 1 && c.moveToFirst() && !c.isNull(0) && c.getString(0) == "ok"
      }
      if (!integrityOk) {
        return SnapshotInspection(integrityOk = false, schemaVersion = schemaVersion)
      }
      val hasVaultItemsTable = db.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'vault_items' LIMIT 1",
        null,
      ).use { c -> c.moveToFirst() }
      if (!hasVaultItemsTable) {
        return SnapshotInspection(integrityOk = false, schemaVersion = schemaVersion)
      }
      val expectedBlobs = mutableListOf<SnapshotBlobRef>()
      db.rawQuery(
        "SELECT id, storage_relative_path, size_bytes, content_sha256 FROM vault_items",
        null,
      ).use { cursor ->
        while (cursor.moveToNext()) {
          if (expectedBlobs.size >= MAX_EXPECTED_BLOBS) {
            return SnapshotInspection(integrityOk = false, schemaVersion = schemaVersion)
          }
          if (cursor.isNull(0) || cursor.isNull(1) || cursor.isNull(2) || cursor.isNull(3)) {
            return SnapshotInspection(integrityOk = false, schemaVersion = schemaVersion)
          }
          expectedBlobs += SnapshotBlobRef(
            id = cursor.getString(0),
            storageRelativePath = cursor.getString(1),
            sizeBytes = cursor.getLong(2),
            contentSha256 = cursor.getString(3),
          )
        }
      }
      SnapshotInspection(
        integrityOk = true,
        expectedBlobs = expectedBlobs,
        schemaVersion = schemaVersion,
      )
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
