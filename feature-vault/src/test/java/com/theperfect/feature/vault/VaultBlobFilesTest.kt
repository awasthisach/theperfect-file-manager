package com.theperfect.feature.vault

import java.io.File
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultBlobFilesTest {

  private fun tempDir(): File = createTempDirectory("vault-blob-files-test").toFile()

  @Test
  fun resolveBlobFileOrNull_validRelativePaths_resolveInsideRoot() {
    val root = tempDir()
    val files = VaultBlobFiles(root)

    val direct = files.resolveBlobFileOrNull("item-1.bin")
    val nested = files.resolveBlobFileOrNull("aa/item-2.bin")

    assertNotNull(direct)
    assertNotNull(nested)
    assertEquals(File(root.canonicalFile, "item-1.bin").path, direct!!.path)
    assertEquals(File(root.canonicalFile, "aa/item-2.bin").path, nested!!.path)
  }

  @Test
  fun resolveBlobFileOrNull_rejectsTraversalControlCharsAndDrivePrefixes() {
    val root = tempDir()
    val files = VaultBlobFiles(root)
    val hostile = listOf(
      "",
      "   ",
      "/etc/passwd",
      "../escape.bin",
      "sub/../../escape.bin",
      "sub\\escape.bin",
      "sub/./item.bin",
      "sub//item.bin",
      "item\u0000.bin",
      "item\n.bin",
      "C:item.bin",
      "C:/item.bin",
    )
    for (path in hostile) {
      assertNull("Expected hostile path '$path' to be rejected", files.resolveBlobFileOrNull(path))
    }
  }

  @Test
  fun resolveBlobFileOrNull_rejectsExternalAndInternalSymlinks() {
    val base = tempDir()
    val root = File(base, "blobs").apply { mkdirs() }
    val outside = File(base, "outside").apply { mkdirs() }
    val outsideSecret = File(outside, "secret.bin").apply { writeText("OUTSIDE") }
    val realBlob = File(root, "real.bin").apply { writeText("REAL") }
    val subDir = File(root, "linked-dir")
    Files.createSymbolicLink(subDir.toPath(), outside.toPath())
    Files.createSymbolicLink(File(root, "ext-alias.bin").toPath(), outsideSecret.toPath())
    Files.createSymbolicLink(File(root, "int-alias.bin").toPath(), realBlob.toPath())

    val files = VaultBlobFiles(root)

    assertNull(files.resolveBlobFileOrNull("linked-dir/secret.bin"))
    assertNull(files.resolveBlobFileOrNull("ext-alias.bin"))
    assertNull(files.resolveBlobFileOrNull("int-alias.bin"))
    files.deleteBlobFileIfExists("int-alias.bin")
    assertEquals("REAL", realBlob.readText())
    assertTrue(outsideSecret.exists())
  }

  @Test
  fun resolveBlobFileOrNull_rejectsSymlinkedBlobsRoot() {
    val base = tempDir()
    val realRoot = File(base, "real-blobs").apply { mkdirs() }
    val linkedRoot = File(base, "linked-blobs")
    Files.createSymbolicLink(linkedRoot.toPath(), realRoot.toPath())

    assertNull(VaultBlobFiles(linkedRoot).resolveBlobFileOrNull("a.bin"))
  }
}
