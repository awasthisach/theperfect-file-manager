package com.theperfect.core.data

import android.content.Context
import android.content.ContextWrapper
import androidx.room.DatabaseConfiguration
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.theperfect.core.data.db.DatabaseMigrations
import com.theperfect.core.data.db.ThePerfectDatabase
import com.theperfect.core.data.db.ThePerfectDatabase_Impl
import com.theperfect.core.data.repository.RoomVaultCatalogRepository
import com.theperfect.core.model.VaultFolder
import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.VaultTag
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sun.misc.Unsafe

/**
 * Regression test for C-01: executes the REAL KSP-generated [ThePerfectDatabase_Impl],
 * [com.theperfect.core.data.dao.FolderDao_Impl], and [RoomVaultCatalogRepository] against real
 * SQLite ([BundledSQLiteDriver]) to verify that re-upserting an existing folder does NOT trigger
 * SQLite `INSERT OR REPLACE` deletion and `ON DELETE CASCADE` data loss.
 */
class FolderUpsertCascadeRegressionTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class TestDatabaseContext : ContextWrapper(null) {
    override fun getDatabasePath(name: String): File = File(name)
  }

  private fun testContextStub(): Context {
    // RoomConnectionManager calls context.getDatabasePath(name) even when sqliteDriver is provided.
    // Allocating an uninitialized ContextWrapper subclass avoids adding Robolectric for this JVM test.
    val theUnsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
    val unsafe = theUnsafe.get(null) as Unsafe
    return unsafe.allocateInstance(TestDatabaseContext::class.java) as Context
  }

  private fun openRealDatabase(): Pair<ThePerfectDatabase, () -> Unit> {
    val dbFile = tempFolder.newFile("folder_upsert_regression.db")
    val migrations = RoomDatabase.MigrationContainer().apply {
      addMigrations(*DatabaseMigrations.ALL)
    }
    val executor = Executors.newSingleThreadExecutor()
    val config = DatabaseConfiguration(
      context = testContextStub(),
      name = dbFile.absolutePath,
      sqliteOpenHelperFactory = null,
      migrationContainer = migrations,
      callbacks = null,
      allowMainThreadQueries = false,
      journalMode = RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING,
      queryExecutor = executor,
      transactionExecutor = executor,
      multiInstanceInvalidationServiceIntent = null,
      requireMigration = true,
      allowDestructiveMigrationOnDowngrade = false,
      migrationNotRequiredFrom = null,
      copyFromAssetPath = null,
      copyFromFile = null,
      copyFromInputStream = null,
      prepackagedDatabaseCallback = null,
      typeConverters = emptyList(),
      autoMigrationSpecs = emptyList(),
      allowDestructiveMigrationForAllTables = false,
      sqliteDriver = BundledSQLiteDriver(),
      queryCoroutineContext = Dispatchers.IO,
    )
    val db = ThePerfectDatabase_Impl().also { it.init(config) }
    return db to {
      db.close()
      executor.shutdownNow()
    }
  }

  @Test
  fun upsertFolder_onExistingRoot_preservesChildrenItemsAndTagCrossRefs_andEnforcesForeignKeys() = runBlocking {
    val (database, closeDb) = openRealDatabase()
    try {
      val repository = RoomVaultCatalogRepository(
        folderDao = database.folderDao(),
        vaultItemDao = database.vaultItemDao(),
        tagDao = database.tagDao(),
      )

      // 1. Insert vault-root.
      val initialRoot = VaultFolder(
        id = "vault-root",
        name = "Vault",
        parentId = null,
        createdAtEpochMs = 1_000L,
        updatedAtEpochMs = 1_000L,
      )
      repository.upsertFolder(initialRoot)

      // 2. Insert child folder referencing vault-root.
      val childFolder = VaultFolder(
        id = "child-folder-1",
        name = "Receipts",
        parentId = "vault-root",
        createdAtEpochMs = 1_010L,
        updatedAtEpochMs = 1_010L,
      )
      repository.upsertFolder(childFolder)

      // 3. Insert vault item referencing vault-root.
      val vaultItem = VaultItemRecord(
        id = "item-1",
        folderId = "vault-root",
        displayName = "Passport Note",
        mimeType = "text/plain",
        sizeBytes = 42L,
        contentSha256 = "abcdef0123456789",
        storageRelativePath = "item-1.tpvb",
        createdAtEpochMs = 1_020L,
        updatedAtEpochMs = 1_020L,
      )
      repository.upsertItem(vaultItem)

      // 4. Insert tag and item-tag cross-reference.
      val tag = VaultTag(
        id = "tag-1",
        name = "Important",
        createdAtEpochMs = 1_030L,
      )
      repository.upsertTag(tag)
      repository.attachTagToItem(itemId = vaultItem.id, tagId = tag.id)

      // Verify seed state before re-upsert.
      assertEquals(2, repository.observeFolders().first().size)
      assertEquals(1, repository.observeItemsInFolder("vault-root", includeTrashed = true).first().size)
      assertEquals(1, repository.observeTagsForItem("item-1").first().size)

      // 5. Call production upsertFolder again with the same vault-root ID and updated metadata.
      val updatedRoot = VaultFolder(
        id = "vault-root",
        name = "Vault Updated",
        parentId = null,
        createdAtEpochMs = 1_000L,
        updatedAtEpochMs = 2_000L,
      )
      repository.upsertFolder(updatedRoot)

      // 6. Verify all dependent records survive.
      val foldersAfter = repository.observeFolders().first().associateBy { it.id }
      assertEquals("Child folder must survive root upsert", 2, foldersAfter.size)
      assertNotNull("child-folder-1 must still exist", foldersAfter["child-folder-1"])
      assertEquals("vault-root", foldersAfter["child-folder-1"]?.parentId)

      val itemsAfter = repository.observeItemsInFolder("vault-root", includeTrashed = true).first()
      assertEquals("Vault items must survive root upsert", 1, itemsAfter.size)
      assertEquals("item-1", itemsAfter[0].id)
      assertEquals("item-1.tpvb", itemsAfter[0].storageRelativePath)

      val tagsAfter = repository.observeTagsForItem("item-1").first()
      assertEquals("Item-tag cross-reference must survive root upsert", 1, tagsAfter.size)
      assertEquals("tag-1", tagsAfter[0].id)

      // 7. Verify updated folder metadata is persisted (preserving ID and createdAtEpochMs).
      val persistedRoot = foldersAfter["vault-root"]
      assertNotNull("vault-root must still exist", persistedRoot)
      assertEquals("Vault Updated", persistedRoot?.name)
      assertEquals(1_000L, persistedRoot?.createdAtEpochMs)
      assertEquals(2_000L, persistedRoot?.updatedAtEpochMs)

      // 8. Verify foreign-key constraints remain enabled on Room's active connection.
      var orphanRejected = false
      try {
        repository.upsertItem(
          vaultItem.copy(
            id = "orphan-item-1",
            folderId = "non-existent-folder",
          ),
        )
      } catch (_: SQLiteException) {
        orphanRejected = true
      }
      assertTrue("Foreign key enforcement must reject orphan vault_items", orphanRejected)
    } finally {
      closeDb()
    }
  }

  @Test
  fun upsertFolder_withIdenticalMetadata_succeedsAndPreservesChildren_andRejectsInvalidParentFk() = runBlocking {
    val (database, closeDb) = openRealDatabase()
    try {
      val repository = RoomVaultCatalogRepository(
        folderDao = database.folderDao(),
        vaultItemDao = database.vaultItemDao(),
        tagDao = database.tagDao(),
      )
      val root = VaultFolder(
        id = "vault-root",
        name = "Vault",
        parentId = null,
        createdAtEpochMs = 1_000L,
        updatedAtEpochMs = 1_000L,
      )
      repository.upsertFolder(root)
      repository.upsertFolder(
        VaultFolder(
          id = "child-folder-1",
          name = "Docs",
          parentId = "vault-root",
          createdAtEpochMs = 1_010L,
          updatedAtEpochMs = 1_010L,
        ),
      )

      // Re-upsert identical row: UPDATE must report 1 matched row (no PK conflict) and preserve child.
      repository.upsertFolder(root)
      assertEquals(2, repository.observeFolders().first().size)

      // Inserting a new folder referencing a non-existent parent must fail FK check (not be ignored).
      var invalidParentRejected = false
      try {
        repository.upsertFolder(
          VaultFolder(
            id = "orphan-folder-1",
            name = "Orphan",
            parentId = "does-not-exist",
            createdAtEpochMs = 1_020L,
            updatedAtEpochMs = 1_020L,
          ),
        )
      } catch (_: SQLiteException) {
        invalidParentRejected = true
      }
      assertTrue("Foreign key enforcement must reject invalid parent_id", invalidParentRejected)
    } finally {
      closeDb()
    }
  }
}
