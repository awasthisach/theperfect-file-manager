package com.theperfect.feature.vault

import com.theperfect.core.security.PassphraseWrappedDek
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule

class VaultBackupExporterTest {
  @get:Rule val tmp = TemporaryFolder()

  @Test
  fun export_doesNotIncludeFilesReachedThroughSymlinksOutsideBlobRoot() {
    val root = tmp.newFolder("vault-root")
    val blobs = File(root, "blobs").apply { mkdirs() }
    val staging = File(root, "staging").apply { mkdirs() }
    val outside = File(root, "outside-sentinel.bin").apply {
      writeText("MUST_NOT_APPEAR_IN_VAULT_BACKUP")
    }
    val regularBlob = File(blobs, "regular.bin").apply { writeText("encrypted-blob") }
    val linkedBlob = File(blobs, "external.bin")
    Files.createSymbolicLink(linkedBlob.toPath(), outside.toPath())

    val archive = ByteArrayOutputStream()
    VaultBackupExporter(blobs, staging).export(
      output = archive,
      passphraseWrappedDek = PassphraseWrappedDek(
        salt = ByteArray(16) { 1 },
        iv = ByteArray(12) { 2 },
        ciphertextWithTag = ByteArray(48) { 3 },
        iterations = 600_000,
      ),
      writeSnapshot = { it.writeText("encrypted-snapshot") },
    )

    var linkedEntryIncluded = false
    var regularEntryIncluded = false
    ZipInputStream(archive.toByteArray().inputStream()).use { zip ->
      var entry = zip.nextEntry
      while (entry != null) {
        if (entry.name == "blobs/external.bin") {
          linkedEntryIncluded = true
          assertTrue(zip.readBytes().toString(Charsets.UTF_8).contains("MUST_NOT_APPEAR_IN_VAULT_BACKUP"))
        }
        if (entry.name == "blobs/regular.bin") {
          regularEntryIncluded = true
        }
        zip.closeEntry()
        entry = zip.nextEntry
      }
    }

    assertFalse(
      "Backup must not include a file reached through a symlink outside the blob root.",
      linkedEntryIncluded,
    )
    assertTrue("Ordinary encrypted blob files must remain included.", regularEntryIncluded)
  }
}
