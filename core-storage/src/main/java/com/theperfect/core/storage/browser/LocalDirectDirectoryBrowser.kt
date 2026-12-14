package com.theperfect.core.storage.browser

import com.theperfect.core.model.browser.BrowserEntry
import com.theperfect.core.model.browser.BrowserSource
import com.theperfect.core.model.browser.DirectDirectoryBrowser
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Direct filesystem directory browser used ONLY on API 30+ when `MANAGE_EXTERNAL_STORAGE` is granted
 * (`BrowserAccessMode.MANAGE_ALL_FILES`).
 *
 * Strictly filters out any path equal to or located inside [excludedRootPaths] (such as app-private
 * Vault blob directories, key envelopes, and SQLCipher database directories) so locked Vault artifacts
 * never appear in regular storage browsing.
 */
class LocalDirectDirectoryBrowser : DirectDirectoryBrowser {

  override fun listDirectory(
    directoryPath: String,
    excludedRootPaths: Set<String>,
  ): List<BrowserEntry> {
    val dir = File(directoryPath)
    if (!dir.isDirectory) return emptyList()

    val normalizedExcluded = excludedRootPaths
      .mapNotNull { normalizePathOrNull(it) }
      .toSet()

    val dirCanonical = canonicalOrAbsolute(dir)
    if (isExcluded(dirCanonical, normalizedExcluded)) {
      return emptyList()
    }

    val children = dir.listFiles() ?: return emptyList()
    return children.mapNotNull { child ->
      val childCanonical = canonicalOrAbsolute(child)
      if (isExcluded(childCanonical, normalizedExcluded)) {
        return@mapNotNull null
      }
      val isDir = child.isDirectory
      val name = child.name.ifBlank { childCanonical }
      BrowserEntry(
        id = childCanonical,
        displayName = name,
        isDirectory = isDir,
        mimeType = if (isDir) MIME_DIRECTORY else guessMimeType(name),
        sizeBytes = if (isDir) null else child.length().takeIf { it >= 0L },
        lastModifiedEpochMs = child.lastModified().takeIf { it > 0L },
        source = BrowserSource.DIRECT_VOLUME,
        pathOrUri = childCanonical,
      )
    }
  }

  private fun isExcluded(
    canonicalPath: String,
    excludedRoots: Set<String>,
  ): Boolean = excludedRoots.any { root ->
    canonicalPath == root || canonicalPath.startsWith("$root${File.separator}")
  }

  private fun normalizePathOrNull(rawPath: String): String? {
    val trimmed = rawPath.trim()
    if (trimmed.isEmpty()) return null
    return canonicalOrAbsolute(File(trimmed)).trimEnd(File.separatorChar)
  }

  private fun canonicalOrAbsolute(file: File): String =
    try {
      file.canonicalPath
    } catch (_: IOException) {
      file.absolutePath
    }

  private fun guessMimeType(displayName: String): String {
    val ext = displayName.substringAfterLast('.', missingDelimiterValue = "")
      .lowercase(Locale.ROOT)
    return when (ext) {
      "pdf" -> "application/pdf"
      "txt", "md", "log", "csv" -> "text/plain"
      "json" -> "application/json"
      "jpg", "jpeg" -> "image/jpeg"
      "png" -> "image/png"
      "webp" -> "image/webp"
      "gif" -> "image/gif"
      "mp4", "mkv" -> "video/mp4"
      "mp3", "m4a", "wav" -> "audio/mpeg"
      "zip" -> "application/zip"
      else -> "application/octet-stream"
    }
  }

  companion object {
    const val MIME_DIRECTORY: String = "vnd.android.document/directory"
  }
}
