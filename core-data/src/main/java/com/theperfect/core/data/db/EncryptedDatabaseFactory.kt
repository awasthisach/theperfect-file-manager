package com.theperfect.core.data.db

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.theperfect.core.data.repository.RoomEmbeddingIndexStore
import com.theperfect.core.data.repository.RoomFileInventoryStore
import com.theperfect.core.data.repository.RoomIndexControlStore
import com.theperfect.core.data.repository.RoomOcrTextStore
import com.theperfect.core.data.repository.RoomVaultCatalogRepository
import com.theperfect.core.model.VaultCatalogRepository
import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.OcrTextStore
import java.io.Closeable
import java.util.Arrays
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * Holds raw database key material in memory until explicitly wiped.
 * Rejects empty key material so an unencrypted plaintext database can never be opened.
 */
class DatabaseKeyMaterial private constructor(
  private val rawBytes: ByteArray,
) {
  @Volatile
  private var wiped: Boolean = false

  fun copyBytes(): ByteArray {
    check(!wiped) { "DatabaseKeyMaterial has already been wiped." }
    return rawBytes.copyOf()
  }

  fun wipe() {
    if (!wiped) {
      Arrays.fill(rawBytes, 0.toByte())
      wiped = true
    }
  }

  fun isWiped(): Boolean = wiped

  companion object {
    const val MIN_KEY_BYTES: Int = 32

    fun fromBytes(bytes: ByteArray): DatabaseKeyMaterial {
      require(bytes.size >= MIN_KEY_BYTES) {
        "Encrypted database key must be at least $MIN_KEY_BYTES bytes."
      }
      require(bytes.any { it != 0.toByte() }) {
        "Encrypted database key must not be all zeros."
      }
      return DatabaseKeyMaterial(bytes.copyOf())
    }
  }
}

fun interface SqlCipherLibraryLoader {
  fun load()
}

object SystemSqlCipherLibraryLoader : SqlCipherLibraryLoader {
  override fun load() {
    System.loadLibrary("sqlcipher")
  }
}

/**
 * Room callback enforcing SQLite foreign key constraints on every opened connection (OD-06).
 */
object ForeignKeyEnforcementCallback : RoomDatabase.Callback() {
  override fun onOpen(db: SupportSQLiteDatabase) {
    super.onOpen(db)
    db.setForeignKeyConstraintsEnabled(true)
    db.execSQL("PRAGMA foreign_keys = ON")
  }
}

/**
 * Encapsulated session handle for an opened encrypted Room + SQLCipher database.
 * Keeps Room internals private to `:core-data` while exposing repository access and explicit close().
 */
class EncryptedVaultSession internal constructor(
  private val database: ThePerfectDatabase,
) : Closeable {
  val catalogRepository: VaultCatalogRepository = RoomVaultCatalogRepository(
    folderDao = database.folderDao(),
    vaultItemDao = database.vaultItemDao(),
    tagDao = database.tagDao(),
  )

  val fileInventoryStore: FileInventoryStore = RoomFileInventoryStore(
    indexedFileDao = database.indexedFileDao(),
  )

  val ocrTextStore: OcrTextStore = RoomOcrTextStore(
    ocrTextDao = database.ocrTextDao(),
  )

  val embeddingIndexStore: EmbeddingIndexStore = RoomEmbeddingIndexStore(
    embeddingVectorDao = database.embeddingVectorDao(),
  )

  val indexControlStore: IndexControlStore = RoomIndexControlStore(
    indexControlDao = database.indexControlDao(),
  )

  /**
   * Writes an encrypted, WAL-consistent snapshot of this database to [target] (must not exist).
   * [keyBytes] is the raw SQLCipher key; the caller owns it and must wipe it.
   *
   * Security note (SQLCIPHER-KEY-LIT): SQLite `ATTACH DATABASE ... KEY` grammar does not accept a
   * raw key blob via `?` binding across all SQLCipher builds, so this method validates a non-zero
   * >= 32-byte key, encodes it from a wiped `CharArray`, and sanitizes any SQLite exception message
   * so raw key hex can never escape through exception strings, logs, or crash reports.
   */
  fun exportEncryptedSnapshot(target: java.io.File, keyBytes: ByteArray) {
    require(!target.exists()) { "Snapshot target already exists." }
    require(keyBytes.size >= DatabaseKeyMaterial.MIN_KEY_BYTES) {
      "Snapshot encryption key must be at least ${DatabaseKeyMaterial.MIN_KEY_BYTES} bytes."
    }
    require(keyBytes.any { it != 0.toByte() }) {
      "Snapshot encryption key must not be all zeros."
    }
    val hexChars = CharArray(keyBytes.size * 2)
    val db = database.openHelper.writableDatabase
    var attached = false
    var exportSucceeded = false
    try {
      val digits = "0123456789abcdef"
      for (i in keyBytes.indices) {
        val v = keyBytes[i].toInt() and 0xFF
        hexChars[i * 2] = digits[v ushr 4]
        hexChars[i * 2 + 1] = digits[v and 0x0F]
      }
      val keyLiteral = "x'" + String(hexChars) + "'"
      try {
        db.execSQL("ATTACH DATABASE ? AS snapshot KEY $keyLiteral", arrayOf(target.absolutePath))
        attached = true
      } catch (e: RuntimeException) {
        val state = runCatching {
          " open=${db.isOpen} tx=${db.inTransaction()} wal=${db.isWriteAheadLoggingEnabled}"
        }.getOrElse { " state-err=${it.javaClass.simpleName}" }
        val frames = e.stackTrace.take(4).joinToString("<-") {
          "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}"
        }
        throw java.io.IOException(
          "Failed to attach encrypted snapshot database.${sanitizedSqliteErrorTag(e, "$state frames=$frames")}",
        )
      }
      try {
        db.query("SELECT sqlcipher_export('snapshot')").use { it.moveToFirst() }
        exportSucceeded = true
      } catch (e: RuntimeException) {
        throw java.io.IOException("Failed to export encrypted SQLCipher snapshot.${sanitizedSqliteErrorTag(e)}")
      }
    } finally {
      Arrays.fill(hexChars, '\u0000')
      if (attached) {
        try {
          db.execSQL("DETACH DATABASE snapshot")
        } catch (e: RuntimeException) {
          if (exportSucceeded) {
            throw java.io.IOException("Failed to detach encrypted snapshot database.${sanitizedSqliteErrorTag(e)}")
          }
          // Preserve earlier attach/export failure without exposing internal SQL text.
        }
      }
    }
  }

  private fun sanitizedSqliteErrorTag(error: RuntimeException, extraState: String = ""): String {
    val msg = error.message.orEmpty().lowercase()
    val code = SQLITE_ERROR_CODE_REGEX.find(error.message.orEmpty())?.groupValues?.get(1)
    val reason = when {
      msg.contains("connection pool has been closed") -> "pool-closed"
      msg.contains("already-closed") || msg.contains("re-open") -> "already-closed"
      msg.contains("database is closed") || msg.contains("not open") -> "db-closed"
      msg.contains("no current transaction") -> "no-tx"
      msg.contains("in a transaction") || msg.contains("within a transaction") -> "in-tx"
      msg.contains("write-ahead logging") -> "wal"
      msg.contains("readonly") || msg.contains("read-only") -> "read-only"
      msg.contains("locked") || msg.contains("busy") -> "locked"
      msg.contains("bind") -> "bind"
      msg.contains("attach") -> "attach"
      msg.contains("cannot perform this operation") -> "cannot-perform"
      else -> "other"
    }
    val codePart = if (code != null) " code=$code" else ""
    return " [${error.javaClass.simpleName}$codePart reason=$reason$extraState]"
  }

  private companion object {
    val SQLITE_ERROR_CODE_REGEX = Regex("""\(code\s+(\d+)\)""")
  }

  override fun close() {
    database.close()
  }
}

/**
 * Single authoritative builder for The Perfect's SQLCipher-encrypted Room database.
 * - Never falls back to a plaintext database or legacy database name.
 * - Never enables fallbackToDestructiveMigration().
 * - Always enables WAL mode and PRAGMA foreign_keys = ON.
 */
class EncryptedDatabaseFactory(
  private val libraryLoader: SqlCipherLibraryLoader = SystemSqlCipherLibraryLoader,
  private val openHelperFactoryProvider: (ByteArray) -> SupportSQLiteOpenHelper.Factory = { keyCopy ->
    SupportOpenHelperFactory(keyCopy, null, true)
  },
) {
  fun create(
    context: Context,
    keyMaterial: DatabaseKeyMaterial,
  ): ThePerfectDatabase {
    val passphraseCopy = keyMaterial.copyBytes()
    libraryLoader.load()
    val openHelperFactory = openHelperFactoryProvider(passphraseCopy)
    return Room.databaseBuilder(
      context.applicationContext,
      ThePerfectDatabase::class.java,
      ThePerfectDatabase.DATABASE_NAME,
    )
      .openHelperFactory(openHelperFactory)
      .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
      .addMigrations(*DatabaseMigrations.ALL)
      .addCallback(ForeignKeyEnforcementCallback)
      .build()
  }

  fun openSession(
    context: Context,
    keyMaterial: DatabaseKeyMaterial,
  ): EncryptedVaultSession = EncryptedVaultSession(create(context, keyMaterial))
}
