package com.theperfect.core.data.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import java.io.File
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/** Backup snapshot को app की उसी key-mode से read-only खोलकर integrity_check चलाता है। live DB नहीं छूता। */
object SqlCipherSnapshotProbe {
  fun passes(context: Context, file: File, keyBytes: ByteArray): Boolean {
    SystemSqlCipherLibraryLoader.load()
    val config = SupportSQLiteOpenHelper.Configuration.builder(context)
      .name(file.absolutePath)
      .callback(object : SupportSQLiteOpenHelper.Callback(1) {
        override fun onCreate(db: SupportSQLiteDatabase) = Unit
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
      })
      .noBackupDirectory(true)
      .build()
    val helper = SupportOpenHelperFactory(keyBytes.copyOf(), null, true).create(config)
    return try {
      helper.readableDatabase.query("PRAGMA integrity_check").use { c ->
        c.moveToFirst() && c.getString(0) == "ok"
      }
    } catch (_: RuntimeException) {
      false
    } finally {
      helper.close()
    }
  }
}
