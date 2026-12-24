package com.theperfect.core.storage.browser

import com.theperfect.core.model.browser.SafTreeGrant
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafUriValidatorAndGrantStoreTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun safUriValidator_acceptsValidContentUris_andRejectsNonContentOrMalformedUris() {
    assertTrue(
      SafUriValidator.isValidContentUri(
        "content://com.android.externalstorage.documents/tree/primary%3ADocuments"
      )
    )
    assertFalse(SafUriValidator.isValidContentUri(""))
    assertFalse(SafUriValidator.isValidContentUri("   "))
    assertFalse(SafUriValidator.isValidContentUri("file:///storage/emulated/0/Documents"))
    assertFalse(SafUriValidator.isValidContentUri("/storage/emulated/0/Documents"))
    assertFalse(SafUriValidator.isValidContentUri("https://example.com/tree/primary"))
    assertFalse(SafUriValidator.isValidContentUri("content://"))
    assertFalse(SafUriValidator.isValidContentUri("content:///missing-authority"))
    assertFalse(SafUriValidator.isValidContentUri("content://bad authority/tree/doc"))
  }

  @Test
  fun fileSafTreeGrantStore_persistsGrantsAcrossRecreation_andRemovesCleanly() {
    val file = File(tempFolder.newFolder("saf_store"), "saf_grants.properties")
    val grant1 = SafTreeGrant(
      treeUriString = "content://com.android.externalstorage.documents/tree/primary%3ADocuments",
      displayLabel = "Documents",
      grantedAtEpochMs = 1_000L,
    )
    val grant2 = SafTreeGrant(
      treeUriString = "content://com.android.externalstorage.documents/tree/1234-5678%3APhotos",
      displayLabel = "Photos",
      grantedAtEpochMs = 2_000L,
    )

    val writer = FileSafTreeGrantStore(file)
    assertTrue(writer.readGrants().isEmpty())

    writer.saveGrant(grant1)
    writer.saveGrant(grant2)

    val recreated = FileSafTreeGrantStore(file)
    val loaded = recreated.readGrants()
    assertEquals(2, loaded.size)
    assertEquals(grant2, loaded[0])
    assertEquals(grant1, loaded[1])

    recreated.removeGrant(grant1.treeUriString)
    val afterRemove = FileSafTreeGrantStore(file).readGrants()
    assertEquals(listOf(grant2), afterRemove)
  }
  @Test
  fun fileSafTreeGrantStore_rejectsCorruptGrantCountAboveSupportedLimit() {
    val file = File(tempFolder.newFolder("saf_store_corrupt"), "saf_grants.properties")
    file.writeText(
      """
      grant.count=257
      grant.0.uri=content://com.android.externalstorage.documents/tree/primary%3ADocuments
      grant.0.label=Documents
      grant.0.granted_at=1000
      """.trimIndent()
    )

    val error = runCatching { FileSafTreeGrantStore(file).readGrants() }.exceptionOrNull()
    assertTrue("Unsupported record counts must fail closed", error is IOException)
  }


  @Test
  fun fileSafTreeGrantStore_doesNotOverwriteExistingFileWhenPropertiesCannotBeRead() {
    val file = File(tempFolder.newFolder("saf_store_unreadable"), "saf_grants.properties")
    val original = """grant.count=1
grant.0.uri=\uZZZZ
"""
    file.writeText(original)

    val error = runCatching {
      FileSafTreeGrantStore(file).saveGrant(
        SafTreeGrant(
          treeUriString = "content://com.android.externalstorage.documents/tree/primary%3APictures",
          displayLabel = "Pictures",
          grantedAtEpochMs = 3_000L,
        )
      )
    }.exceptionOrNull()

    assertTrue("Unreadable persisted grants must fail closed with IOException", error is IOException)
    assertEquals("The original persisted grant data must remain untouched", original, file.readText())
  }

  @Test
  fun fileSafTreeGrantStore_rejectsDuplicateUriAndMissingOrInvalidCountWithoutOverwriting() {
    val duplicateFile = File(tempFolder.newFolder("saf_store_dup"), "saf_grants.properties")
    val dupContent = """
      grant.count=2
      grant.0.uri=content://com.android.externalstorage.documents/tree/primary%3ADocuments
      grant.0.label=Docs1
      grant.0.granted_at=1000
      grant.1.uri=content://com.android.externalstorage.documents/tree/primary%3ADocuments
      grant.1.label=Docs2
      grant.1.granted_at=2000
    """.trimIndent()
    duplicateFile.writeText(dupContent)
    assertTrue(runCatching { FileSafTreeGrantStore(duplicateFile).readGrants() }.exceptionOrNull() is IOException)
    assertEquals(dupContent, duplicateFile.readText())

    val missingCountFile = File(tempFolder.newFolder("saf_store_nocount"), "saf_grants.properties")
    missingCountFile.writeText("grant.0.uri=content://com.android.externalstorage.documents/tree/primary%3ADocuments\n")
    assertTrue(runCatching { FileSafTreeGrantStore(missingCountFile).readGrants() }.exceptionOrNull() is IOException)

    val badCountFile = File(tempFolder.newFolder("saf_store_badcount"), "saf_grants.properties")
    badCountFile.writeText("grant.count=abc\n")
    assertTrue(runCatching { FileSafTreeGrantStore(badCountFile).readGrants() }.exceptionOrNull() is IOException)
  }

}
