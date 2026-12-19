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
   */
  fun exportEncryptedSnapshot(target: java.io.File, keyBytes: ByteArray) {
    require(!target.exists()) { "Snapshot target already exists." }
    val keyLiteral = "x'" + keyBytes.joinToString("") { "%02x".format(it) } + "'"
    val db = database.openHelper.writableDatabase
    db.execSQL("ATTACH DATABASE ? AS snapshot KEY \"" + keyLiteral + "\"", arrayOf(target.absolutePath))
    try {
      db.query("SELECT sqlcipher_export('snapshot')").use { it.moveToFirst() }
    } finally {
      db.execSQL("DETACH DATABASE snapshot")
    }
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
