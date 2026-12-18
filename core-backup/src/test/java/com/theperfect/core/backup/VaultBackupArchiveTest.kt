package com.theperfect.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultBackupArchiveTest {
  @get:Rule val tmp = TemporaryFolder()

  @Test
  fun roundTrip_preservesEntryContents() {
    val src = tmp.newFolder("src")
    val db = File(src, "vault.db").apply { writeBytes(byteArrayOf(1, 2, 3)) }
    val blobDir = File(src, "blobs").apply { mkdirs() }
    val blob = File(blobDir, "abc.bin").apply { writeBytes(byteArrayOf(9, 8)) }

    val raw = ByteArrayOutputStream()
    VaultBackupArchive.write(raw, listOf(BackupEntry("db/vault.db", db), BackupEntry("blobs/abc.bin", blob)))

    val dest = tmp.newFolder("dest")
    VaultBackupArchive.extract(ByteArrayInputStream(raw.toByteArray()), dest)

    assertArrayEquals(byteArrayOf(1, 2, 3), File(dest, "db/vault.db").readBytes())
    assertArrayEquals(byteArrayOf(9, 8), File(dest, "blobs/abc.bin").readBytes())
    assertTrue(File(dest, VaultBackupArchive.MANIFEST_NAME).isFile)
  }

  @Test
  fun write_rejectsTraversalNames() {
    val src = tmp.newFolder("src2")
    val f = File(src, "x.bin").apply { writeBytes(byteArrayOf(1)) }
    assertRejects { VaultBackupArchive.write(ByteArrayOutputStream(), listOf(BackupEntry("../escape.bin", f))) }
  }

  @Test
  fun write_rejectsReservedManifestName() {
    val src = tmp.newFolder("src3")
    val f = File(src, "m.bin").apply { writeBytes(byteArrayOf(1)) }
    assertRejects { VaultBackupArchive.write(ByteArrayOutputStream(), listOf(BackupEntry(VaultBackupArchive.MANIFEST_NAME, f))) }
  }

  @Test
  fun extract_rejectsCraftedTraversalEntry() {
    val raw = ByteArrayOutputStream()
    ZipOutputStream(raw).use { z ->
      z.putNextEntry(ZipEntry("../evil.txt"))
      z.write(byteArrayOf(1))
      z.closeEntry()
    }
    val out = tmp.newFolder("out")
    assertRejects { VaultBackupArchive.extract(ByteArrayInputStream(raw.toByteArray()), out) }
    assertTrue(!File(out.parentFile, "evil.txt").exists())
  }

  private fun assertRejects(block: () -> Unit) {
    try {
      block()
      fail("Expected IllegalArgumentException")
    } catch (expected: IllegalArgumentException) {
      // expected
    }
  }
}
