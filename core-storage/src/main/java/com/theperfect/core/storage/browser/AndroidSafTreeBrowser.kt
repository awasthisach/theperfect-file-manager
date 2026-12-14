package com.theperfect.core.storage.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.theperfect.core.model.browser.BrowserEntry
import com.theperfect.core.model.browser.BrowserSource
import com.theperfect.core.model.browser.SafTreeBrowser
import com.theperfect.core.model.browser.SafTreeGrant

/**
 * Android framework [SafTreeBrowser] backed by [DocumentsContract] and [Context.getContentResolver]
 * for API 26-29 (`BrowserAccessMode.SAF_FALLBACK`).
 *
 * Uses platform `DocumentsContract` directly (`assistant default`, zero extra library dependencies,
 * zero network calls). Real SAF picker dialogs and persistable grant survival across reboots remain
 * NOT VERIFIED until executed on physical Android hardware.
 */
class AndroidSafTreeBrowser(
  private val appContext: Context,
) : SafTreeBrowser {

  fun takePersistableReadPermission(treeUri: Uri): Boolean = runCatching {
    appContext.contentResolver.takePersistableUriPermission(
      treeUri,
      Intent.FLAG_GRANT_READ_URI_PERMISSION,
    )
  }.isSuccess

  fun releasePersistableReadPermission(treeUri: Uri) {
    runCatching {
      appContext.contentResolver.releasePersistableUriPermission(
        treeUri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION,
      )
    }
  }

  override fun resolveRootDocumentId(treeUriString: String): String? {
    if (!SafUriValidator.isValidContentUri(treeUriString)) return null
    return runCatching {
      DocumentsContract.getTreeDocumentId(Uri.parse(treeUriString))
    }.getOrNull()
  }

  override fun resolveTreeLabel(treeUriString: String): String {
    if (!SafUriValidator.isValidContentUri(treeUriString)) {
      return SafUriValidator.deriveFallbackLabel(treeUriString)
    }
    val treeUri = Uri.parse(treeUriString)
    val rootDocId = resolveRootDocumentId(treeUriString)
      ?: return SafUriValidator.deriveFallbackLabel(treeUriString)
    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
    val queriedName = runCatching {
      appContext.contentResolver.query(
        docUri,
        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
        null,
        null,
        null,
      )?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
      }
    }.getOrNull()?.trim()

    return queriedName?.takeIf { it.isNotEmpty() }
      ?: SafUriValidator.deriveFallbackLabel(treeUriString)
  }

  override fun listChildDocuments(
    treeUriString: String,
    parentDocumentId: String,
  ): List<BrowserEntry> {
    if (!SafUriValidator.isValidContentUri(treeUriString) || parentDocumentId.isBlank()) {
      return emptyList()
    }
    val treeUri = Uri.parse(treeUriString)
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
    val projection = arrayOf(
      DocumentsContract.Document.COLUMN_DOCUMENT_ID,
      DocumentsContract.Document.COLUMN_DISPLAY_NAME,
      DocumentsContract.Document.COLUMN_MIME_TYPE,
      DocumentsContract.Document.COLUMN_SIZE,
      DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )

    val entries = mutableListOf<BrowserEntry>()
    appContext.contentResolver.query(
      childrenUri,
      projection,
      null,
      null,
      null,
    )?.use { cursor ->
      val docIdCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
      val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
      val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
      val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
      val modifiedCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

      while (cursor.moveToNext()) {
        val docId = if (docIdCol >= 0) cursor.getString(docIdCol) else null
        if (docId.isNullOrBlank()) continue
        val displayName = (if (nameCol >= 0) cursor.getString(nameCol) else null)
          ?.takeIf { it.isNotBlank() }
          ?: docId
        val mimeType = (if (mimeCol >= 0) cursor.getString(mimeCol) else null)
          ?.takeIf { it.isNotBlank() }
          ?: "application/octet-stream"
        val isDir = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
        val sizeBytes = if (!isDir && sizeCol >= 0 && !cursor.isNull(sizeCol)) {
          cursor.getLong(sizeCol).takeIf { it >= 0L }
        } else {
          null
        }
        val lastModified = if (modifiedCol >= 0 && !cursor.isNull(modifiedCol)) {
          cursor.getLong(modifiedCol).takeIf { it > 0L }
        } else {
          null
        }
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId).toString()
        entries.add(
          BrowserEntry(
            id = documentUri,
            displayName = displayName,
            isDirectory = isDir,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            lastModifiedEpochMs = lastModified,
            source = BrowserSource.SAF_TREE,
            pathOrUri = documentUri,
            treeUriString = treeUriString,
            documentId = docId,
          )
        )
      }
    }
    return entries
  }

  override fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> {
    val activeReadUris = runCatching {
      appContext.contentResolver.persistedUriPermissions
        .filter { it.isReadPermission }
        .map { it.uri.toString() }
        .toSet()
    }.getOrElse { return savedGrants }

    return savedGrants.filter { it.treeUriString in activeReadUris }
  }
}
