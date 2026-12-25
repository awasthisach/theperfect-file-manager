package com.theperfect.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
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

  @Test
  fun extract_rejectsHostileNamesAndControlCharacters() {
    val hostileNames = listOf(
      "/etc/passwd",
      "blobs\\..\\evil.txt",
      "C:evil.txt",
      "C:/evil.txt",
      "blobs/evil\u0000.bin",
      "blobs/evil\n.bin",
      "blobs/./a.bin",
      "blobs//a.bin",
      "blobs/..",
    )
    for ((idx, name) in hostileNames.withIndex()) {
      val raw = zipWithEntry(name, byteArrayOf(1))
      val out = tmp.newFolder("out-hostile-$idx")
      assertRejects { VaultBackupArchive.extract(ByteArrayInputStream(raw), out) }
      assertTrue("Hostile entry '$name' must not extract files", out.listFiles().orEmpty().isEmpty())
    }
  }

  @Test
  fun extract_rejectsSiblingPrefixTraversal() {
    val out = tmp.newFolder("out-prefix")
    val sibling = tmp.newFolder("out-prefix-evil")
    val raw = zipWithEntry("../${sibling.name}/pwn.txt", byteArrayOf(42))
    assertRejects { VaultBackupArchive.extract(ByteArrayInputStream(raw), out) }
    assertFalse(File(sibling, "pwn.txt").exists())
  }

  @Test
  fun extract_rejectsSymlinkDirectoryEscape() {
    val out = tmp.newFolder("out-sym-dir")
    val outside = tmp.newFolder("outside-sym-target")
    Files.createSymbolicLink(File(out, "blobs").toPath(), outside.toPath())

    val raw = zipWithEntry("blobs/escape.bin", byteArrayOf(9))
    assertRejects { VaultBackupArchive.extract(ByteArrayInputStream(raw), out) }
    assertFalse(File(outside, "escape.bin").exists())
  }

  @Test
  fun extract_rejectsInternalSymlinkOverwrite() {
    val out = tmp.newFolder("out-sym-file")
    val existing = File(out, "existing.bin").apply { writeBytes(byteArrayOf(7, 7)) }
    Files.createSymbolicLink(File(out, "alias.bin").toPath(), existing.toPath())

    val raw = zipWithEntry("alias.bin", byteArrayOf(1, 2, 3))
    assertRejects { VaultBackupArchive.extract(ByteArrayInputStream(raw), out) }
    assertArrayEquals(byteArrayOf(7, 7), existing.readBytes())
  }

  @Test
  fun extract_rejectsOverwritingExistingFile() {
    val out = tmp.newFolder("out-overwrite")
    val existing = File(out, "existing.bin").apply { writeBytes(byteArrayOf(5, 6)) }
    val raw = zipWithEntry("existing.bin", byteArrayOf(9))
    assertRejects { VaultBackupArchive.extract(ByteArrayInputStream(raw), out) }
    assertArrayEquals(byteArrayOf(5, 6), existing.readBytes())
  }

  @Test
  fun extract_rejectsDuplicateNormalizedEntry() {
    val raw = ByteArrayOutputStream()
    ZipOutputStream(raw).use { z ->
      z.putNextEntry(ZipEntry("blobs/a.bin"))
      z.write(byteArrayOf(1))
      z.closeEntry()
      z.putNextEntry(ZipEntry("blobs/A.bin"))
      z.write(byteArrayOf(2))
      z.closeEntry()
    }
    val out = tmp.newFolder("out-dup")
    assertRejects { VaultBackupArchive.extract(ByteArrayInputStream(raw.toByteArray()), out) }
    assertTrue(!File(out, "blobs/a.bin").exists())
  }

  @Test
  fun extract_rejectsTooManyEntries() {
    val raw = ByteArrayOutputStream()
    ZipOutputStream(raw).use { z ->
      repeat(3) { i ->
        z.putNextEntry(ZipEntry("blobs/$i.bin"))
        z.write(byteArrayOf(i.toByte()))
        z.closeEntry()
      }
    }
    val out = tmp.newFolder("out-count")
    assertRejects {
      VaultBackupArchive.extract(
        ByteArrayInputStream(raw.toByteArray()),
        out,
        ArchiveExtractLimits(maxEntries = 2),
      )
    }
    assertTrue(!File(out, "blobs/0.bin").exists())
  }

  @Test
  fun extract_rejectsDirectoryEntriesWhenTheyExceedEntryLimit_andCleansCreatedDirectories() {
    val raw = ByteArrayOutputStream()
    ZipOutputStream(raw).use { z ->
      z.putNextEntry(ZipEntry("blobs/"))
      z.closeEntry()
      z.putNextEntry(ZipEntry("blobs/a.bin"))
      z.write(byteArrayOf(1))
      z.closeEntry()
    }
    val out = tmp.newFolder("out-directory-count")
    assertRejects {
      VaultBackupArchive.extract(
        ByteArrayInputStream(raw.toByteArray()),
        out,
        ArchiveExtractLimits(maxEntries = 1),
      )
    }
    assertFalse(File(out, "blobs").exists())
  }

  @Test
  fun extract_rejectsOversizedEntryAndDeletesPartialFile() {
    val raw = ByteArrayOutputStream()
    ZipOutputStream(raw).use { z ->
      z.putNextEntry(ZipEntry("blobs/big.bin"))
      z.write(ByteArray(32) { 7 })
      z.closeEntry()
    }
    val out = tmp.newFolder("out-entry")
    assertRejects {
      VaultBackupArchive.extract(
        ByteArrayInputStream(raw.toByteArray()),
        out,
        ArchiveExtractLimits(maxEntryBytes = 16L, maxTotalBytes = 64L),
      )
    }
    assertTrue(!File(out, "blobs/big.bin").exists())
    assertFalse(File(out, "blobs").exists())
  }

  @Test
  fun extract_rejectsTotalSizeExceeded() {
    val raw = ByteArrayOutputStream()
    ZipOutputStream(raw).use { z ->
      z.putNextEntry(ZipEntry("blobs/a.bin"))
      z.write(ByteArray(12) { 1 })
      z.closeEntry()
      z.putNextEntry(ZipEntry("blobs/b.bin"))
      z.write(ByteArray(12) { 2 })
      z.closeEntry()
    }
    val out = tmp.newFolder("out-total")
    assertRejects {
      VaultBackupArchive.extract(
        ByteArrayInputStream(raw.toByteArray()),
        out,
        ArchiveExtractLimits(maxEntryBytes = 16L, maxTotalBytes = 20L),
      )
    }
    assertTrue(!File(out, "blobs/a.bin").exists())
    assertTrue(!File(out, "blobs/b.bin").exists())
    assertFalse(File(out, "blobs").exists())
  }

  @Test
  fun extract_rejectsExcessiveDepth() {
    val raw = ByteArrayOutputStream()
    ZipOutputStream(raw).use { z ->
      z.putNextEntry(ZipEntry("a/b/c/d/file.bin"))
      z.write(byteArrayOf(1))
      z.closeEntry()
    }
    val out = tmp.newFolder("out-depth")
    assertRejects {
      VaultBackupArchive.extract(
        ByteArrayInputStream(raw.toByteArray()),
        out,
        ArchiveExtractLimits(maxDepth = 3),
      )
    }
    assertTrue(!File(out, "a/b/c/d/file.bin").exists())
  }

  @Test
  fun extract_rejectsOversizedManifestAndCleansUp() {
    for ((idx, name) in listOf(VaultBackupArchive.MANIFEST_NAME, "Manifest.txt").withIndex()) {
      val payload = ("format_version=1\n# " + "A".repeat(4096)).toByteArray(Charsets.UTF_8)
      val raw = zipWithEntry(name, payload)
      val out = tmp.newFolder("out-manifest-$idx")
      assertRejects { VaultBackupArchive.extract(ByteArrayInputStream(raw), out) }
      assertTrue("Oversized $name must be cleaned up on rejection", out.listFiles().orEmpty().isEmpty())
    }
  }

  private fun zipWithEntry(name: String, content: ByteArray): ByteArray =
    ByteArrayOutputStream().also { out ->
      ZipOutputStream(out).use { z ->
        z.putNextEntry(ZipEntry(name))
        z.write(content)
        z.closeEntry()
      }
    }.toByteArray()

  private fun assertRejects(block: () -> Unit) {
    try {
      block()
      fail("Expected IllegalArgumentException")
    } catch (expected: IllegalArgumentException) {
      // expected
    }
  }
}
