package com.theperfect.feature.vault

import com.theperfect.core.security.VaultBlobCipher
import java.io.Closeable
import java.io.File

/** Result of writing one encrypted note blob: the file written and the SHA-256 of its plaintext. */
internal data class VaultWrittenBlob(
  val file: File,
  val contentSha256: String,
)

/**
 * Encrypts a note's plaintext and writes it atomically as a vault blob.
 * Extracted from [VaultUiViewModel] (AUD-17). Catalog and UI state stay in the ViewModel.
 */
internal class VaultBlobWriter<S : Closeable>(
  private val sessionController: VaultSessionController<S>,
  private val blobCipher: VaultBlobCipher,
  private val blobFiles: VaultBlobFiles,
) {

  fun writeEncryptedNote(
    itemId: String,
    relativePath: String,
    plaintextBytes: ByteArray,
  ): VaultWrittenBlob {
    val targetFile = blobFiles.resolveBlobFileOrNull(relativePath)
      ?: throw IllegalStateException("Invalid vault blob relative path.")
    val contentSha256 = blobFiles.sha256Hex(plaintextBytes)
    val encryptedBytes = sessionController.withUnlockedFileBlobKey { blobKey ->
      blobCipher.encryptBytes(
        blobKey = blobKey,
        blobId = itemId,
        plaintext = plaintextBytes,
      )
    }
    blobFiles.writeBytesAtomically(targetFile, encryptedBytes)
    return VaultWrittenBlob(file = targetFile, contentSha256 = contentSha256)
  }
}
