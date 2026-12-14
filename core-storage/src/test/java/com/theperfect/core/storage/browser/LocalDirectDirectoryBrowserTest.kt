package com.theperfect.core.storage.browser

import com.theperfect.core.model.browser.BrowserSource
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalDirectDirectoryBrowserTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun listDirectory_listsRegularEntries_andExcludesVaultRootDirectories() {
    val root = tempFolder.newFolder("volume_root")
    val docsDir = File(root, "Documents").apply { mkdirs() }
    val vaultDir = File(root, "vault").apply { mkdirs() }
    File(vaultDir, "secret.tpvb").writeText("ciphertext")
    val noteFile = File(root, "notes.txt").apply { writeText("hello world") }

    val browser = LocalDirectDirectoryBrowser()
    val entries = browser.listDirectory(
      directoryPath = root.absolutePath,
      excludedRootPaths = setOf(vaultDir.absolutePath),
    )

    val names = entries.map { it.displayName }.toSet()
    assertTrue("Regular subfolder must be listed", "Documents" in names)
    assertTrue("Regular file must be listed", "notes.txt" in names)
    assertFalse("Vault directory must be strictly excluded", "vault" in names)

    val noteEntry = entries.first { it.displayName == "notes.txt" }
    assertEquals(BrowserSource.DIRECT_VOLUME, noteEntry.source)
    assertEquals("text/plain", noteEntry.mimeType)
    assertEquals(noteFile.length(), noteEntry.sizeBytes)

    val docsEntry = entries.first { it.displayName == "Documents" }
    assertTrue(docsEntry.isDirectory)
    assertEquals(docsDir.canonicalPath, docsEntry.pathOrUri)

    // Attempting to browse inside an excluded vault root directly returns emptyList.
    assertTrue(
      browser.listDirectory(
        directoryPath = vaultDir.absolutePath,
        excludedRootPaths = setOf(vaultDir.absolutePath),
      ).isEmpty()
    )
  }
}
