package com.theperfect.core.storage.inventory

import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexSkipReason
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.StorageVolumeDescriptor
import com.theperfect.core.model.search.StorageVolumeKind
import com.theperfect.core.model.search.StorageVolumeProvider
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalFileInventoryEnumeratorTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun enumerate_indexesSupportedFilesAcrossInternalAndSdVolumesAndSkipsUnmounted() {
    val internalRoot = tempFolder.newFolder("internal")
    val sdRoot = tempFolder.newFolder("sdcard_1234")
    val unmountedSd = File(tempFolder.root, "sdcard_missing")

    val photo = File(internalRoot, "DCIM/vacation.jpg").apply {
      parentFile?.mkdirs()
      writeBytes(ByteArray(128) { 1 })
    }
    val pdf = File(internalRoot, "Docs/invoice.pdf").apply {
      parentFile?.mkdirs()
      writeText("%PDF-1.4")
    }
    val sdNote = File(sdRoot, "Notes/hindi.txt").apply {
      parentFile?.mkdirs()
      writeText("नमस्ते दस्तावेज़")
    }
    val sdWebp = File(sdRoot, "Gallery/poster.webp").apply {
      parentFile?.mkdirs()
      writeBytes(ByteArray(64) { 2 })
    }
    val video = File(sdRoot, "Movies/clip.mp4").apply {
      parentFile?.mkdirs()
      writeBytes(ByteArray(32) { 3 })
    }

    val provider = StorageVolumeProvider {
      listOf(
        StorageVolumeDescriptor("primary", internalRoot.canonicalPath, StorageVolumeKind.INTERNAL, isMounted = true),
        StorageVolumeDescriptor("sd-1234", sdRoot.canonicalPath, StorageVolumeKind.REMOVABLE_SD, isMounted = true),
        StorageVolumeDescriptor("sd-off", unmountedSd.absolutePath, StorageVolumeKind.REMOVABLE_SD, isMounted = false),
      )
    }

    val enumerator = LocalFileInventoryEnumerator(provider)
    val result = enumerator.enumerate(
      policy = IndexScanPolicy(vaultRootPaths = emptySet()),
      nowEpochMs = 10_000L,
    )

    assertEquals(setOf("primary", "sd-1234"), result.mountedVolumeIds)
    assertEquals(4, result.discoveredFiles.size)

    val byName = result.discoveredFiles.associateBy { it.displayName }
    assertEquals("image/jpeg", byName.getValue("vacation.jpg").mimeType)
    assertEquals(IndexableMediaType.IMAGE, byName.getValue("vacation.jpg").mediaType)
    assertEquals("primary", byName.getValue("vacation.jpg").volumeId)
    assertEquals(photo.canonicalPath, byName.getValue("vacation.jpg").canonicalPath)

    assertEquals(IndexableMediaType.PDF, byName.getValue("invoice.pdf").mediaType)
    assertEquals(pdf.canonicalPath, byName.getValue("invoice.pdf").canonicalPath)

    assertEquals("sd-1234", byName.getValue("hindi.txt").volumeId)
    assertEquals(IndexableMediaType.TEXT, byName.getValue("hindi.txt").mediaType)
    assertEquals(sdNote.canonicalPath, byName.getValue("hindi.txt").canonicalPath)

    assertEquals("image/webp", byName.getValue("poster.webp").mimeType)
    assertEquals(sdWebp.canonicalPath, byName.getValue("poster.webp").canonicalPath)

    assertTrue(
      "Video clip must be skipped as UNSUPPORTED_TYPE",
      result.skippedFiles.any { it.path == video.canonicalPath && it.reason == IndexSkipReason.UNSUPPORTED_TYPE },
    )
    assertTrue(
      "Unmounted SD card must be recorded as VOLUME_UNMOUNTED",
      result.skippedFiles.any { it.reason == IndexSkipReason.VOLUME_UNMOUNTED },
    )
  }

  @Test
  fun enumerate_enforcesVaultExclusionHiddenSystemSkipExcludedFolderAndSizeCap() {
    val root = tempFolder.newFolder("storage")
    val vaultDir = File(root, "private_vault").apply { mkdirs() }
    val excludedDir = File(root, "DoNotIndex").apply { mkdirs() }

    val allowedDoc = File(root, "Work/report.docx").apply {
      parentFile?.mkdirs()
      writeBytes(ByteArray(200) { 7 })
    }
    val vaultSecret = File(vaultDir, "secret.txt").apply { writeText("top secret") }
    val vaultDbCopy = File(root, "the_perfect_vault.db").apply { writeBytes(ByteArray(64) { 9 }) }
    val hiddenThumb = File(root, ".thumbnails/thumb.png").apply {
      parentFile?.mkdirs()
      writeBytes(ByteArray(32) { 4 })
    }
    val systemAndroidData = File(root, "Android/data/pkg/note.txt").apply {
      parentFile?.mkdirs()
      writeText("app cache")
    }
    val dotFile = File(root, "Work/.hidden.txt").apply { writeText("hidden") }
    val excludedNote = File(excludedDir, "private.txt").apply { writeText("excluded") }
    val oversized = File(root, "Work/huge.pdf").apply { writeBytes(ByteArray(2048) { 5 }) }

    // Create a symlink inside Work pointing into the vault to verify canonical path exclusion.
    val vaultSymlink = File(root, "Work/link_to_vault.txt")
    Files.createSymbolicLink(vaultSymlink.toPath(), vaultSecret.toPath())

    val enumerator = LocalFileInventoryEnumerator {
      listOf(StorageVolumeDescriptor("primary", root.canonicalPath, StorageVolumeKind.INTERNAL, isMounted = true))
    }

    val result = enumerator.enumerate(
      policy = IndexScanPolicy(
        vaultRootPaths = setOf(vaultDir.canonicalPath),
        excludedFolderPaths = setOf(excludedDir.canonicalPath),
        maxFileSizeBytes = 1024L,
      ),
      nowEpochMs = 20_000L,
    )

    assertEquals(listOf(allowedDoc.canonicalPath), result.discoveredFiles.map { it.canonicalPath })
    assertFalse(result.discoveredFiles.any { it.canonicalPath.contains("private_vault") })
    assertFalse(result.discoveredFiles.any { it.displayName == "secret.txt" || it.displayName == "link_to_vault.txt" })

    val reasons = result.skippedFiles.map { it.reason }.toSet()
    assertTrue(IndexSkipReason.VAULT_PATH in reasons)
    assertTrue(IndexSkipReason.HIDDEN_OR_SYSTEM_PATH in reasons)
    assertTrue(IndexSkipReason.EXCLUDED_FOLDER in reasons)
    assertTrue(IndexSkipReason.EXCEEDS_SIZE_LIMIT in reasons)

    assertTrue(result.skippedFiles.any { it.path == vaultDbCopy.canonicalPath && it.reason == IndexSkipReason.VAULT_PATH })
    assertTrue(result.skippedFiles.any { it.path == oversized.canonicalPath && it.reason == IndexSkipReason.EXCEEDS_SIZE_LIMIT })
    assertTrue(result.skippedFiles.any { it.path == dotFile.canonicalPath && it.reason == IndexSkipReason.HIDDEN_OR_SYSTEM_PATH })
    assertTrue(result.skippedFiles.any { it.path == excludedDir.canonicalPath && it.reason == IndexSkipReason.EXCLUDED_FOLDER })
    assertFalse(result.discoveredFiles.any { it.pathEquals(hiddenThumb) || it.pathEquals(systemAndroidData) || it.pathEquals(excludedNote) })
  }

  private fun com.theperfect.core.model.search.IndexedFileMetadata.pathEquals(file: File): Boolean =
    canonicalPath == file.canonicalPath
}
