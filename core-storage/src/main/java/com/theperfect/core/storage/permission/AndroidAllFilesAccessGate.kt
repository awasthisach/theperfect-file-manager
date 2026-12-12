package com.theperfect.core.storage.permission

import android.os.Build
import android.os.Environment
import com.theperfect.core.model.search.AllFilesAccessGate
import com.theperfect.core.model.search.AllFilesAccessStatus

/**
 * Android runtime [AllFilesAccessGate] backed by [Environment.isExternalStorageManager] on API 30+.
 *
 * On API 26-29, returns [AllFilesAccessStatus.NOT_SUPPORTED] with zero fallback to legacy
 * external storage permissions (left to SAF fallback).
 */
class AndroidAllFilesAccessGate(
  private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
  private val externalStorageManagerCheck: () -> Boolean = {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()
  },
) : AllFilesAccessGate {

  override fun currentStatus(): AllFilesAccessStatus {
    if (sdkIntProvider() < Build.VERSION_CODES.R) {
      return AllFilesAccessStatus.NOT_SUPPORTED
    }
    return if (externalStorageManagerCheck()) {
      AllFilesAccessStatus.GRANTED
    } else {
      AllFilesAccessStatus.REQUIRED
    }
  }
}
