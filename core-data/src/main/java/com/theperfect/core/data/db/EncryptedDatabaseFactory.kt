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
  private val appContext: Context,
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
   * Security & concurrency notes:
   * - SQLite `ATTACH DATABASE ... KEY` grammar does not accept a raw key blob via `?` binding
   *   across all SQLCipher builds, so this method validates a non-zero >= 32-byte key, encodes it
   *   from a wiped `CharArray`, and sanitizes any exception message so raw key hex can never escape.
   * - Executes `ATTACH` / `sqlcipher_export` / `DETACH` on an isolated non-WAL connection after
   *   checkpointing the live WAL pool so Android/SQLCipher never calls `disableWriteAheadLogging()`
   *   on Room's active connection pool (which caused `IllegalStateException` inside
   *   `SQLiteConnectionPool.reconfigure` during concurrent `InvalidationTracker` activity).
   */
  fun exportEncryptedSnapshot(target: java.io.File, keyBytes: ByteArray) {
    require(!target.exists()) { "Snapshot target already exists." }
    require(keyBytes.size >= DatabaseKeyMaterial.MIN_KEY_BYTES) {
      "Snapshot encryption key must be at least ${DatabaseKeyMaterial.MIN_KEY_BYTES} bytes."
    }
    require(keyBytes.any { it != 0.toByte() }) {
      "Snapshot encryption key must not be all zeros."
    }
    val liveDb = database.openHelper.writableDatabase
    val livePath = requireNotNull(liveDb.path) { "Live encrypted database path is unavailable." }
    val dbVersion = liveDb.version.coerceAtLeast(1)
    // Flush committed WAL frames into the main DB file while keeping Room's WAL pool active.
    liveDb.query("PRAGMA wal_checkpoint(FULL)").use { it.moveToFirst() }

    val sourceConfig = SupportSQLiteOpenHelper.Configuration.builder(appContext)
      .name(livePath)
      .callback(object : SupportSQLiteOpenHelper.Callback(dbVersion) {
        override fun onCreate(db: SupportSQLiteDatabase) = Unit
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
      })
      .noBackupDirectory(true)
      .build()
    val sourceKeyCopy = keyBytes.copyOf()
    val isolatedHelper = try {
      SupportOpenHelperFactory(sourceKeyCopy, null, true).create(sourceConfig)
    } catch (t: Throwable) {
      Arrays.fill(sourceKeyCopy, 0.toByte())
      throw t
    }

    val db = try {
      isolatedHelper.writableDatabase
    } catch (e: RuntimeException) {
      isolatedHelper.close()
      throw java.io.IOException("Failed to open encrypted database for snapshot export.${sanitizedSqliteErrorTag(e)}")
    }
    val hexChars = CharArray(keyBytes.size * 2)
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
        throw java.io.IOException("Failed to attach encrypted snapshot database.${sanitizedSqliteErrorTag(e)}")
      }
      try {
        db.query("SELECT sqlcipher_export('snapshot')").use { it.moveToFirst() }
        // sqlcipher_export copies schema objects and rows, but not SQLite database header
        // metadata such as user_version. Preserve Room's schema version in the snapshot.
        db.execSQL("PRAGMA snapshot.user_version = $dbVersion")
        val exportedVersion = db.query("PRAGMA snapshot.user_version").use { cursor ->
          check(cursor.moveToFirst()) { "Snapshot schema version is unavailable." }
          cursor.getInt(0)
        }
        check(exportedVersion == dbVersion) { "Snapshot schema version was not preserved." }
        exportSucceeded = true
      } catch (e: RuntimeException) {
        throw java.io.IOException("Failed to export encrypted SQLCipher snapshot.${sanitizedSqliteErrorTag(e)}")
      }
    } finally {
      Arrays.fill(hexChars, '\u0000')
      try {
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
      } finally {
        isolatedHelper.close()
      }
    }
  }

  private fun sanitizedSqliteErrorTag(error: RuntimeException): String {
    val code = SQLITE_ERROR_CODE_REGEX.find(error.message.orEmpty())?.groupValues?.get(1)
    return if (code != null) {
      " [${error.javaClass.simpleName} code=$code]"
    } else {
      " [${error.javaClass.simpleName}]"
    }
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
  ): EncryptedVaultSession {
    val appContext = context.applicationContext
    return EncryptedVaultSession(
      database = create(appContext, keyMaterial),
      appContext = appContext,
    )
  }
}
