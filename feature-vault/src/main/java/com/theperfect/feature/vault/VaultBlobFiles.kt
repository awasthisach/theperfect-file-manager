package com.theperfect.feature.vault

import com.theperfect.core.security.writeBytesSyncedAtomically
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * File-level helpers for vault blob storage: path containment, atomic writes and SHA-256 digests.
 * Extracted from [VaultUiViewModel] (AUD-17).
 */
internal class VaultBlobFiles(private val vaultBlobsDir: File) {

  private val HEX_CHARS: CharArray = "0123456789abcdef".toCharArray()

  fun resolveBlobFileOrNull(storageRelativePath: String): File? {
    if (storageRelativePath.isBlank() ||
      storageRelativePath.startsWith("/") ||
      storageRelativePath.contains('\\') ||
      storageRelativePath.any { it.code < 0x20 || it == '\u007f' } ||
      (storageRelativePath.length >= 2 && storageRelativePath[1] == ':' && storageRelativePath[0].isLetter()) ||
      File(storageRelativePath).isAbsolute
    ) {
      return null
    }
    val segments = storageRelativePath.split('/')
    if (segments.any { it == ".." || it == "." || it.isEmpty() }) {
      return null
    }
    if (Files.isSymbolicLink(vaultBlobsDir.toPath())) {
      return null
    }
    if (!vaultBlobsDir.exists()) {
      vaultBlobsDir.mkdirs()
    }
    val canonicalRoot = vaultBlobsDir.canonicalFile
    var current = canonicalRoot.toPath()
    for (segment in segments) {
      current = current.resolve(segment)
      if (Files.isSymbolicLink(current)) {
        return null
      }
    }
    val candidate = File(canonicalRoot, storageRelativePath).canonicalFile
    val rootPrefix = canonicalRoot.path + File.separator
    return if (candidate.path.startsWith(rootPrefix) && !Files.isSymbolicLink(candidate.toPath())) {
      candidate
    } else {
      null
    }
  }

  fun writeBytesAtomically(
    targetFile: File,
    bytes: ByteArray,
  ) {
    writeBytesSyncedAtomically(targetFile, bytes)
  }

  /** Deletes the blob at [storageRelativePath] if it resolves inside the vault blobs dir. */
  fun deleteBlobFileIfExists(storageRelativePath: String) {
    val blobFile = resolveBlobFileOrNull(storageRelativePath)
    if (blobFile != null && blobFile.exists()) {
      blobFile.delete()
    }
  }

  fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val hex = StringBuilder(digest.size * 2)
    for (b in digest) {
      val v = b.toInt() and 0xFF
      hex.append(HEX_CHARS[v ushr 4])
      hex.append(HEX_CHARS[v and 0x0F])
    }
    return hex.toString()
  }
}
