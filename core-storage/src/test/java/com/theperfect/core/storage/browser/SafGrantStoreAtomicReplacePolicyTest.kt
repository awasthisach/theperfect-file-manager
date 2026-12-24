package com.theperfect.core.storage.browser

import com.theperfect.core.model.browser.SafTreeGrant
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Guards against deleting the previous persisted grant store before replacement succeeds. */
class SafGrantStoreAtomicReplacePolicyTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun grantStore_replacementDoesNotDeletePreviousFileBeforeCommit() {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val relative = "src/main/java/com/theperfect/core/storage/browser/FileSafTreeGrantStore.kt"
    val sourceFile = if (File(cwd, relative).exists()) File(cwd, relative)
      else File(cwd, "core-storage/$relative")
    val source = sourceFile.readText()

    assertTrue(
      "SAF grant store must replace using NIO move with REPLACE_EXISTING",
      source.contains("StandardCopyOption.REPLACE_EXISTING"),
    )
    assertFalse(
      "SAF grant store must never delete the old persisted file before replacement",
      source.contains("file.delete()"),
    )
  }

  @Test
  fun grantStore_replacementFailurePreservesPreviousGrantsAndDeletesTempFile() {
    val dir = tempFolder.newFolder("saf_replace_fail")
    val file = File(dir, "saf_grants.properties")
    val tempFile = File(dir, "saf_grants.properties.tmp")
    val grant1 = SafTreeGrant(
      treeUriString = "content://com.android.externalstorage.documents/tree/primary%3ADocuments",
      displayLabel = "Documents",
      grantedAtEpochMs = 1_000L,
    )
    val grant2 = SafTreeGrant(
      treeUriString = "content://com.android.externalstorage.documents/tree/primary%3APhotos",
      displayLabel = "Photos",
      grantedAtEpochMs = 2_000L,
    )

    FileSafTreeGrantStore(file).saveGrant(grant1)

    val failingStore = FileSafTreeGrantStore(
      file = file,
      moveFile = { _, _ -> throw IOException("simulated atomic/fallback move failure") },
    )
    try {
      failingStore.saveGrant(grant2)
      fail("Expected IOException when move fails")
    } catch (_: IOException) {
      // expected
    }

    assertEquals(listOf(grant1), FileSafTreeGrantStore(file).readGrants())
    assertFalse("Temp file must be deleted after move failure", tempFile.exists())
  }

  @Test
  fun grantStore_deduplicatesDuplicateUriAndRecoversFromCorruptedTempFile() {
    val dir = tempFolder.newFolder("saf_dup_and_tmp")
    val file = File(dir, "saf_grants.properties")
    val tempFile = File(dir, "saf_grants.properties.tmp")
    tempFile.writeText("CORRUPT_PARTIAL_WRITE\u0000\u0001")

    val original = SafTreeGrant(
      treeUriString = "content://com.android.externalstorage.documents/tree/primary%3ADocuments",
      displayLabel = "Docs",
      grantedAtEpochMs = 1_000L,
    )
    val updated = original.copy(displayLabel = "My Docs", grantedAtEpochMs = 2_000L)

    val store = FileSafTreeGrantStore(file)
    store.saveGrant(original)
    store.saveGrant(updated)

    assertEquals(listOf(updated), store.readGrants())
    assertFalse("Temp file must not remain after successful commit", tempFile.exists())
  }
}
