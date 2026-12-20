package com.theperfect.core.data.db

import java.io.File
import net.zetetic.database.sqlcipher.SQLiteDatabase

/** Backup snapshot को DB key से read-only खोलकर integrity_check चलाता है। live DB नहीं छूता। */
object SqlCipherSnapshotProbe {
  fun passes(file: File, keyBytes: ByteArray): Boolean {
    SystemSqlCipherLibraryLoader.load()
    val db = try {
      SQLiteDatabase.openDatabase(file.absolutePath, keyBytes, null, SQLiteDatabase.OPEN_READONLY)
    } catch (_: RuntimeException) {
      return false
    }
    return try {
      db.rawQuery("PRAGMA integrity_check", null).use { c ->
        c.moveToFirst() && c.getString(0) == "ok"
      }
    } catch (_: RuntimeException) {
      false
    } finally {
      db.close()
    }
  }
}
