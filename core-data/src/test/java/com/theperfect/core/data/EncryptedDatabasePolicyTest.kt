package com.theperfect.core.data

import com.theperfect.core.data.dao.FolderDao
import com.theperfect.core.data.dao.TagDao
import com.theperfect.core.data.dao.VaultItemDao
import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.data.db.DatabaseMigrations
import com.theperfect.core.data.db.ThePerfectDatabase
import com.theperfect.core.data.entity.FolderEntity
import com.theperfect.core.data.entity.ItemTagCrossRefEntity
import com.theperfect.core.data.entity.TagEntity
import com.theperfect.core.data.entity.VaultItemEntity
import com.theperfect.core.data.repository.RoomVaultCatalogRepository
import com.theperfect.core.model.VaultFolder
import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.VaultTag
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Security & policy unit tests for Phase 1 encrypted database configuration and repository mapping.
 */
class EncryptedDatabasePolicyTest {

  @Test
  fun keyMaterial_rejectsEmptyShortAndAllZeroKeys() {
    assertThrows(IllegalArgumentException::class.java) {
      DatabaseKeyMaterial.fromBytes(ByteArray(0))
    }
    assertThrows(IllegalArgumentException::class.java) {
      DatabaseKeyMaterial.fromBytes(ByteArray(16) { 1 })
    }
    assertThrows(IllegalArgumentException::class.java) {
      DatabaseKeyMaterial.fromBytes(ByteArray(32) { 0 })
    }
  }

  @Test
  fun keyMaterial_copiesDefensivelyAndWipesCleanly() {
    val callerInput = ByteArray(32) { idx -> (idx + 1).toByte() }
    val keyMaterial = DatabaseKeyMaterial.fromBytes(callerInput)

    // Mutating caller input must not corrupt internal key material.
    callerInput.fill(0)
    val copied = keyMaterial.copyBytes()
    assertEquals(32, copied.size)
    assertEquals(1.toByte(), copied[0])
    assertFalse(keyMaterial.isWiped())

    keyMaterial.wipe()
    assertTrue(keyMaterial.isWiped())
    assertThrows(IllegalStateException::class.java) {
      keyMaterial.copyBytes()
    }
  }

  @Test
  fun migrations_coverContiguousChainFromVersion1ToCurrentSchemaVersion() {
    val migrations = DatabaseMigrations.ALL.sortedBy { it.startVersion }
    assertTrue("At least one migration must be registered", migrations.isNotEmpty())
    assertEquals(1, migrations.first().startVersion)
    for (i in 0 until migrations.lastIndex) {
      assertEquals(
        "Migration chain must not have gaps",
        migrations[i].endVersion,
        migrations[i + 1].startVersion,
      )
    }
    assertEquals(ThePerfectDatabase.SCHEMA_VERSION, migrations.last().endVersion)
  }

  /**
   * Static source check verifying EncryptedDatabaseFactory configuration wiring.
   * Note: This checks source text only and does NOT prove runtime SQLCipher disk encryption.
   */
  @Test
  fun staticCheck_databaseFactorySource_forbidsDestructiveFallbackAndLegacyPlaintextNames() {
    assertEquals("the_perfect_vault.db", ThePerfectDatabase.DATABASE_NAME)

    val cwd = File(System.getProperty("user.dir") ?: ".")
    val rel = "src/main/java/com/theperfect/core/data/db/EncryptedDatabaseFactory.kt"
    val factorySource = (if (File(cwd, rel).exists()) File(cwd, rel) else File(cwd, "core-data/$rel")).readText()

    assertFalse(
      "EncryptedDatabaseFactory must never enable fallbackToDestructiveMigration",
      factorySource.contains(".fallbackToDestructiveMigration"),
    )
    assertTrue(
      "EncryptedDatabaseFactory must wire SupportOpenHelperFactory for SQLCipher",
      factorySource.contains("SupportOpenHelperFactory"),
    )
    assertTrue(
      "EncryptedDatabaseFactory must enforce WAL mode",
      factorySource.contains("WRITE_AHEAD_LOGGING"),
    )
    assertTrue(
      "EncryptedDatabaseFactory must enforce PRAGMA foreign_keys = ON",
      factorySource.contains("PRAGMA foreign_keys = ON"),
    )
    assertFalse(
      "Production code must never branch on isRobolectric",
      factorySource.contains("isRobolectric", ignoreCase = true),
    )
    assertTrue(
      "exportEncryptedSnapshot must reject short keys before constructing SQL",
      factorySource.contains("DatabaseKeyMaterial.MIN_KEY_BYTES"),
    )
    assertTrue(
      "exportEncryptedSnapshot must wipe temporary hex buffer in finally",
      factorySource.contains("Arrays.fill(hexChars"),
    )
    assertTrue(
      "exportEncryptedSnapshot must sanitize RuntimeException messages so SQL key literals cannot leak",
      factorySource.contains("Failed to attach encrypted snapshot database.") &&
        factorySource.contains("Failed to export encrypted SQLCipher snapshot.") &&
        factorySource.contains("Failed to detach encrypted snapshot database."),
    )
    assertTrue(
      "exportEncryptedSnapshot must guard DETACH DATABASE snapshot on attached flag and exportSucceeded",
      factorySource.contains("if (attached)") && factorySource.contains("if (exportSucceeded)"),
    )

    val probeRel = "src/main/java/com/theperfect/core/data/db/SqlCipherSnapshotProbe.kt"
    val probeSource = (if (File(cwd, probeRel).exists()) File(cwd, probeRel) else File(cwd, "core-data/$probeRel")).readText()
    assertTrue(
      "SqlCipherSnapshotProbe must wipe keyCopy if factory creation throws",
      probeSource.contains("Arrays.fill(keyCopy, 0.toByte())"),
    )
  }

  @Test
  fun repository_mapsDomainRecordsAndFiltersTrashedItemsReactively() = runTest {
    val fakeFolderDao = InMemoryFolderDao()
    val fakeItemDao = InMemoryVaultItemDao()
    val fakeTagDao = InMemoryTagDao()
    val repository = RoomVaultCatalogRepository(fakeFolderDao, fakeItemDao, fakeTagDao)

    repository.upsertFolder(
      VaultFolder(
        id = "f-1",
        name = "IDs",
        parentId = null,
        createdAtEpochMs = 100L,
        updatedAtEpochMs = 100L,
      )
    )
    repository.upsertItem(
      VaultItemRecord(
        id = "i-1",
        folderId = "f-1",
        displayName = "passport.pdf",
        mimeType = "application/pdf",
        sizeBytes = 2048L,
        contentSha256 = "deadbeef",
        storageRelativePath = "vault/i-1.enc",
        createdAtEpochMs = 200L,
        updatedAtEpochMs = 200L,
      )
    )
    repository.upsertTag(VaultTag(id = "t-1", name = "Personal", createdAtEpochMs = 250L))
    repository.attachTagToItem(itemId = "i-1", tagId = "t-1")

    assertEquals(1, repository.observeFolders().first().size)
    assertEquals(1, repository.observeItemsInFolder("f-1", includeTrashed = false).first().size)
    assertEquals(listOf("Personal"), repository.observeTagsForItem("i-1").first().map { it.name })

    repository.markItemTrashed("i-1", trashedAtEpochMs = 300L)
    assertTrue(repository.observeItemsInFolder("f-1", includeTrashed = false).first().isEmpty())
    val allItems = repository.observeItemsInFolder("f-1", includeTrashed = true).first()
    assertEquals(1, allItems.size)
    assertTrue(allItems.first().isTrashed)
    assertEquals(300L, allItems.first().trashedAtEpochMs)

    val sampleKey = ByteArray(32) { 7 }
    assertArrayEquals(sampleKey, DatabaseKeyMaterial.fromBytes(sampleKey).copyBytes())
  }

  private class InMemoryFolderDao : FolderDao {
    private val rows = MutableStateFlow<Map<String, FolderEntity>>(emptyMap())

    override fun observeAll(): Flow<List<FolderEntity>> =
      rows.map { map -> map.values.sortedBy { it.name } }

    override suspend fun getById(folderId: String): FolderEntity? = rows.value[folderId]

    override suspend fun insert(folder: FolderEntity) {
      check(folder.id !in rows.value) { "Duplicate folder id: ${folder.id}" }
      rows.value = rows.value + (folder.id to folder)
    }

    override suspend fun update(folder: FolderEntity): Int {
      if (folder.id !in rows.value) return 0
      rows.value = rows.value + (folder.id to folder)
      return 1
    }

    override suspend fun deleteById(folderId: String) {
      rows.value = rows.value - folderId
    }
  }

  private class InMemoryVaultItemDao : VaultItemDao {
    private val rows = MutableStateFlow<Map<String, VaultItemEntity>>(emptyMap())

    override fun observeByFolder(
      folderId: String,
      includeTrashed: Boolean,
    ): Flow<List<VaultItemEntity>> =
      rows.map { map ->
        map.values
          .filter { it.folderId == folderId && (includeTrashed || !it.isTrashed) }
          .sortedByDescending { it.updatedAtEpochMs }
      }

    override suspend fun getById(itemId: String): VaultItemEntity? = rows.value[itemId]

    override suspend fun upsert(item: VaultItemEntity) {
      rows.value = rows.value + (item.id to item)
    }

    override suspend fun markTrashed(
      itemId: String,
      trashedAtEpochMs: Long,
    ) {
      val existing = rows.value[itemId] ?: return
      rows.value = rows.value + (
        itemId to existing.copy(
          isTrashed = true,
          trashedAtEpochMs = trashedAtEpochMs,
          updatedAtEpochMs = trashedAtEpochMs,
        )
      )
    }

    override suspend fun deleteById(itemId: String) {
      rows.value = rows.value - itemId
    }
  }

  private class InMemoryTagDao : TagDao {
    private val tags = MutableStateFlow<Map<String, TagEntity>>(emptyMap())
    private val links = MutableStateFlow<Set<ItemTagCrossRefEntity>>(emptySet())

    override fun observeTagsForItem(itemId: String): Flow<List<TagEntity>> =
      links.map { refs ->
        refs.filter { it.itemId == itemId }
          .mapNotNull { tags.value[it.tagId] }
          .sortedBy { it.name }
      }

    override suspend fun upsertTag(tag: TagEntity) {
      tags.value = tags.value + (tag.id to tag)
    }

    override suspend fun attachTag(crossRef: ItemTagCrossRefEntity) {
      links.value = links.value + crossRef
    }

    override suspend fun detachTag(
      itemId: String,
      tagId: String,
    ) {
      links.value = links.value - ItemTagCrossRefEntity(itemId, tagId)
    }
  }
}
