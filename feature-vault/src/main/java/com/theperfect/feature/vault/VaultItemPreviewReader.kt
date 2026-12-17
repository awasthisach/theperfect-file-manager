package com.theperfect.feature.vault

import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.security.VaultBlobCipher
import java.io.Closeable
import java.util.Arrays
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Reads and decrypts a small vault blob into an in-memory text preview.
 * Extracted from [VaultUiViewModel] (AUD-17). State updates and error mapping stay in the ViewModel.
 * Blobs larger than [MAX_PREVIEW_BLOB_BYTES] are never decrypted into the heap (A3 OOM guard).
 */
internal class VaultItemPreviewReader<S : Closeable>(
  private val sessionController: VaultSessionController<S>,
  private val blobCipher: VaultBlobCipher,
  private val blobFiles: VaultBlobFiles,
  private val ioDispatcher: CoroutineDispatcher,
) {

  suspend fun readOrNull(item: VaultItemRecord): VaultDecryptedItemPreview? = withContext(ioDispatcher) {
    val blobFile = blobFiles.resolveBlobFileOrNull(item.storageRelativePath)
    if (blobFile == null || !blobFile.isFile) {
      return@withContext null
    }
    if (blobFile.length() > MAX_PREVIEW_BLOB_BYTES) {
      return@withContext null
    }
    val encryptedBytes = blobFile.readBytes()
    val decryptedBytes = sessionController.withUnlockedFileBlobKey { blobKey ->
      blobCipher.decryptBytes(
        blobKey = blobKey,
        blobId = item.id,
        encryptedPayload = encryptedBytes,
      )
    }
    try {
      VaultDecryptedItemPreview(
        itemId = item.id,
        displayName = item.displayName,
        contentText = decryptedBytes.toString(Charsets.UTF_8),
      )
    } finally {
      Arrays.fill(decryptedBytes, 0.toByte())
    }
  }

  companion object {
    const val MAX_PREVIEW_BLOB_BYTES: Long = 2L * 1024L * 1024L
  }
}
