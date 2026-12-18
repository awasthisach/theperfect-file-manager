package com.theperfect.feature.vault

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * File-level helpers for vault blob storage: path containment, atomic writes and SHA-256 digests.
 * Extracted from [VaultUiViewModel] (AUD-17). Behavior is unchanged.
 */
internal class VaultBlobFiles(private val vaultBlobsDir: File) {

  private val HEX_CHARS: CharArray = "0123456789abcdef".toCharArray()

  fun resolveBlobFileOrNull(storageRelativePath: String): File? {
    if (storageRelativePath.isBlank() || storageRelativePath.contains("..") || File(storageRelativePath).isAbsolute) {
      return null
    }
    if (!vaultBlobsDir.exists()) {
      vaultBlobsDir.mkdirs()
    }
    val canonicalRoot = vaultBlobsDir.canonicalFile
    val candidate = File(canonicalRoot, storageRelativePath).canonicalFile
    val rootPrefix = canonicalRoot.path + File.separator
    return if (candidate.path.startsWith(rootPrefix)) candidate else null
  }

  fun writeBytesAtomically(
    targetFile: File,
    bytes: ByteArray,
  ) {
    val parent = targetFile.parentFile ?: error("Vault blob file must have a parent directory.")
    parent.mkdirs()
    val tmpFile = File(parent, ".${targetFile.name}.tmp")
    try {
      tmpFile.writeBytes(bytes)
      try {
        Files.move(
          tmpFile.toPath(),
          targetFile.toPath(),
          StandardCopyOption.REPLACE_EXISTING,
          StandardCopyOption.ATOMIC_MOVE,
        )
      } catch (_: AtomicMoveNotSupportedException) {
        Files.move(
          tmpFile.toPath(),
          targetFile.toPath(),
          StandardCopyOption.REPLACE_EXISTING,
        )
      }
    } catch (e: Exception) {
      tmpFile.delete()
      throw e
    }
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
