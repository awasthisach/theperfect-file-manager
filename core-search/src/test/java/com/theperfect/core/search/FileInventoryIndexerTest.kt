package com.theperfect.core.search

import com.theperfect.core.model.search.FileInventoryEnumerator
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.InventoryEnumerationResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileInventoryIndexerTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class FakeFileInventoryStore : FileInventoryStore {
    private val rows = MutableStateFlow<Map<String, IndexedFileMetadata>>(emptyMap())
    var upsertCalls: Int = 0
    var deleteAllCalls: Int = 0

    override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> =
      rows.map { it.values.sortedBy { r -> r.canonicalPath } }

    override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> =
      rows.value.values.sortedBy { it.canonicalPath }

    override suspend fun upsertFile(record: IndexedFileMetadata) {
      upsertCalls++
      rows.value = rows.value + (record.canonicalPath to record)
    }

    override suspend fun deleteByCanonicalPath(canonicalPath: String) {
      rows.value = rows.value - canonicalPath
    }

    override suspend fun deleteAll() {
      deleteAllCalls++
      rows.value = emptyMap()
    }
  }

  @Test
  fun syncInventory_isIncrementalPrunesDeletedOnMountedVolumesAndPreservesUnmountedSdRows() = runTest {
    val store = FakeFileInventoryStore()
    val vaultDir = tempFolder.newFolder("vault")
    val docA = IndexedFileMetadata("/storage/primary/a.pdf", "primary", "a.pdf", "application/pdf", IndexableMediaType.PDF, 100L, 1000L, 5000L)
    val sdPhoto = IndexedFileMetadata("/storage/sd1/p.jpg", "sd-1", "p.jpg", "image/jpeg", IndexableMediaType.IMAGE, 250L, 2000L, 5000L)

    var currentScan = InventoryEnumerationResult(
      discoveredFiles = listOf(docA, sdPhoto),
      skippedFiles = emptyList(),
      mountedVolumeIds = setOf("primary", "sd-1"),
    )
    val indexer = FileInventoryIndexer(
      enumerator = FileInventoryEnumerator { _, _ -> currentScan },
      store = store,
    )
    val policy = IndexScanPolicy(vaultRootPaths = setOf(vaultDir.canonicalPath))

    // Pass 1: inserts both files.
    val pass1 = indexer.syncInventory(policy, nowEpochMs = 5000L)
    assertEquals(2, pass1.insertedOrUpdatedCount)
    assertEquals(0, pass1.unchangedCount)
    assertEquals(0, pass1.removedCount)
    assertEquals(2, store.upsertCalls)

    // Pass 2: unchanged size & mtime -> zero writes.
    val pass2 = indexer.syncInventory(policy, nowEpochMs = 6000L)
    assertEquals(0, pass2.insertedOrUpdatedCount)
    assertEquals(2, pass2.unchangedCount)
    assertEquals(2, store.upsertCalls)

    // Pass 3: docA modified, sd-1 unmounted -> docA re-indexed, sd-1 row preserved until remounted or cleared.
    val docAModified = docA.copy(sizeBytes = 140L, lastModifiedEpochMs = 3000L, indexedAtEpochMs = 7000L)
    currentScan = InventoryEnumerationResult(
      discoveredFiles = listOf(docAModified),
      skippedFiles = emptyList(),
      mountedVolumeIds = setOf("primary"),
    )
    val pass3 = indexer.syncInventory(policy, nowEpochMs = 7000L)
    assertEquals(1, pass3.insertedOrUpdatedCount)
    assertEquals(0, pass3.removedCount)
    assertEquals(2, store.getAllIndexedFiles().size)

    // Pass 4: docA deleted while primary is mounted -> docA pruned, sd-1 still preserved.
    currentScan = InventoryEnumerationResult(
      discoveredFiles = emptyList(),
      skippedFiles = emptyList(),
      mountedVolumeIds = setOf("primary"),
    )
    val pass4 = indexer.syncInventory(policy, nowEpochMs = 8000L)
    assertEquals(1, pass4.removedCount)
    assertEquals(listOf(sdPhoto.canonicalPath), store.getAllIndexedFiles().map { it.canonicalPath })

    // Clear entire index wipes everything including unmounted SD entries.
    indexer.clearEntireIndex()
    assertEquals(1, store.deleteAllCalls)
    assertTrue(store.getAllIndexedFiles().isEmpty())
  }

  @Test
  fun syncInventory_defensivelyRejectsVaultPathsEvenIfEnumeratorEmitsOne() = runTest {
    val store = FakeFileInventoryStore()
    val vaultDir = tempFolder.newFolder("vault_guard")
    val leakedVaultFile = IndexedFileMetadata(
      canonicalPath = "${vaultDir.canonicalPath}/secret.pdf",
      volumeId = "primary",
      displayName = "secret.pdf",
      mimeType = "application/pdf",
      mediaType = IndexableMediaType.PDF,
      sizeBytes = 99L,
      lastModifiedEpochMs = 1000L,
      indexedAtEpochMs = 5000L,
    )

    val indexer = FileInventoryIndexer(
      enumerator = FileInventoryEnumerator { _, _ ->
        InventoryEnumerationResult(
          discoveredFiles = listOf(leakedVaultFile),
          skippedFiles = emptyList(),
          mountedVolumeIds = setOf("primary"),
        )
      },
      store = store,
    )

    val summary = indexer.syncInventory(
      policy = IndexScanPolicy(vaultRootPaths = setOf(vaultDir.canonicalPath)),
      nowEpochMs = 5000L,
    )

    assertEquals(0, summary.insertedOrUpdatedCount)
    assertEquals(1, summary.vaultRejectedCount)
    assertTrue("Vault files must never enter the search index", store.getAllIndexedFiles().isEmpty())
  }
}
