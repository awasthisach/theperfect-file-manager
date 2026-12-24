package com.theperfect.core.storage.browser

import com.theperfect.core.model.browser.SafTreeGrant
import com.theperfect.core.model.browser.SafTreeGrantStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * File-backed app-private SAF tree grant store (`assistant default`).
 *
 * Persists granted `ACTION_OPEN_DOCUMENT_TREE` URIs in `noBackupFilesDir/browser/saf_grants.properties`
 * using atomic temp-file write + rename. Excluded from cloud backup and deterministic on JVM tests.
 */
class FileSafTreeGrantStore(
  private val file: File,
  private val moveFile: (File, File) -> Unit = Companion::defaultAtomicReplace,
) : SafTreeGrantStore {
  private val ioLock = Any()

  override fun readGrants(): List<SafTreeGrant> = synchronized(ioLock) {
    if (!file.isFile) return emptyList()
    val properties = loadPropertiesLocked()
    val rawCount = properties.getProperty(KEY_COUNT)
      ?: throw IOException("Persisted SAF grants are missing their record count.")
    val count = rawCount.toIntOrNull()
      ?: throw IOException("Persisted SAF grants have an invalid record count.")
    if (count !in 0..MAX_GRANTS) {
      throw IOException("Persisted SAF grants have an unsupported record count.")
    }

    val result = mutableListOf<SafTreeGrant>()
    val seen = linkedSetOf<String>()
    for (i in 0 until count) {
      val uri = properties.getProperty("grant.$i.uri")?.trim().orEmpty()
      if (!SafUriValidator.isValidContentUri(uri) || !seen.add(uri)) {
        throw IOException("Persisted SAF grants contain an invalid or duplicate URI.")
      }
      val label = properties.getProperty("grant.$i.label")?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: SafUriValidator.deriveFallbackLabel(uri)
      val grantedAt = properties.getProperty("grant.$i.granted_at")?.toLongOrNull() ?: 0L
      result.add(
        SafTreeGrant(
          treeUriString = uri,
          displayLabel = label,
          grantedAtEpochMs = grantedAt,
        )
      )
    }
    result
  }

  override fun saveGrant(grant: SafTreeGrant) {
    require(SafUriValidator.isValidContentUri(grant.treeUriString)) {
      "SAF tree grant must use a valid content:// URI."
    }
    synchronized(ioLock) {
      val existing = readGrants().filterNot { it.treeUriString == grant.treeUriString }
      val updated = listOf(grant) + existing
      require(updated.size <= MAX_GRANTS) {
        "SAF tree grant limit of $MAX_GRANTS exceeded."
      }
      writeGrantsLocked(updated)
    }
  }

  override fun removeGrant(treeUriString: String) {
    synchronized(ioLock) {
      val existing = readGrants()
      val updated = existing.filterNot { it.treeUriString == treeUriString }
      if (updated.size != existing.size || file.exists()) {
        writeGrantsLocked(updated)
      }
    }
  }

  private fun loadPropertiesLocked(): Properties {
    val properties = Properties()
    try {
      FileInputStream(file).use { input ->
        properties.load(input)
      }
    } catch (e: IOException) {
      // Never treat an unreadable persisted store as empty: a later save would erase existing grants.
      throw e
    } catch (e: IllegalArgumentException) {
      // Properties.load throws IllegalArgumentException for malformed Unicode escapes.
      throw IOException("Persisted SAF grants are malformed; refusing to overwrite them.", e)
    }
    return properties
  }

  private fun writeGrantsLocked(grants: List<SafTreeGrant>) {
    val parent = file.parentFile
    if (parent != null && !parent.exists()) {
      parent.mkdirs()
    }
    val properties = Properties()
    properties.setProperty(KEY_COUNT, grants.size.toString())
    grants.forEachIndexed { index, grant ->
      properties.setProperty("grant.$index.uri", grant.treeUriString)
      properties.setProperty("grant.$index.label", grant.displayLabel)
      properties.setProperty("grant.$index.granted_at", grant.grantedAtEpochMs.toString())
    }

    val tempFile = File(parent ?: file.absoluteFile.parentFile, "${file.name}.tmp")
    try {
      FileOutputStream(tempFile).use { output ->
        properties.store(output, "The Perfect SAF tree grants")
        output.fd.sync()
      }
      moveFile(tempFile, file)
    } catch (e: Exception) {
      tempFile.delete()
      throw e
    }
  }

  companion object {
    private const val KEY_COUNT = "grant.count"
    private const val MAX_GRANTS = 256

    private fun defaultAtomicReplace(tempFile: File, targetFile: File) {
      try {
        Files.move(
          tempFile.toPath(),
          targetFile.toPath(),
          StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING,
        )
      } catch (_: AtomicMoveNotSupportedException) {
        // Keep the previous store intact if the non-atomic replacement also fails.
        Files.move(
          tempFile.toPath(),
          targetFile.toPath(),
          StandardCopyOption.REPLACE_EXISTING,
        )
      }
    }
  }
}
