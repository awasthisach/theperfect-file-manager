package com.theperfect.core.storage.inventory

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import com.theperfect.core.model.search.AllFilesAccessGate
import com.theperfect.core.model.search.AllFilesAccessStatus
import com.theperfect.core.model.search.StorageVolumeDescriptor
import com.theperfect.core.model.search.StorageVolumeKind
import com.theperfect.core.model.search.StorageVolumeProvider
import com.theperfect.core.storage.permission.AndroidAllFilesAccessGate
import java.io.File
import java.io.IOException

/**
 * Snapshot of a single platform storage volume root ([android.os.storage.StorageVolume.getDirectory]).
 */
data class RawStorageVolume(
  val id: String?,
  val directory: File?,
  val isPrimary: Boolean,
  val isRemovable: Boolean,
  val isMounted: Boolean,
)

/**
 * Android runtime implementation of [StorageVolumeProvider] gated by [AllFilesAccessGate]
 * (`MANAGE_EXTERNAL_STORAGE`, S-2 personal use, OD-20; zero network calls).
 *
 * - API 30+ with [AllFilesAccessStatus.GRANTED]: enumerates full volume roots via
 *   [StorageManager.getStorageVolumes] and [android.os.storage.StorageVolume.getDirectory]
 *   across internal storage and mounted removable SD cards.
 * - API 30+ with [AllFilesAccessStatus.REQUIRED] or API 26-29 ([AllFilesAccessStatus.NOT_SUPPORTED]):
 *   returns an empty list and does NOT fall back to legacy storage permissions or deprecated
 *   `Environment.getExternalStorageDirectory()` (API 26-29 remains on SAF fallback).
 *
 * Real device volume enumeration across internal storage and removable SD cards remains
 * NOT VERIFIED until executed on physical Android hardware.
 */
class AndroidStorageVolumeProvider(
  private val permissionGate: AllFilesAccessGate,
  private val volumeSource: () -> List<RawStorageVolume>,
) : StorageVolumeProvider {

  constructor(
    appContext: Context,
    permissionGate: AllFilesAccessGate = AndroidAllFilesAccessGate(),
  ) : this(
    permissionGate = permissionGate,
    volumeSource = { readAndroidStorageVolumes(appContext) },
  )

  override fun getVolumes(): List<StorageVolumeDescriptor> {
    if (permissionGate.currentStatus() != AllFilesAccessStatus.GRANTED) {
      return emptyList()
    }
    return volumeSource().mapNotNull { volume ->
      val dir = volume.directory ?: return@mapNotNull null
      val canonical = canonicalPathOrAbsolute(dir)
      val kind = if (volume.isRemovable && !volume.isPrimary) {
        StorageVolumeKind.REMOVABLE_SD
      } else {
        StorageVolumeKind.INTERNAL
      }
      val id = volume.id ?: if (volume.isPrimary) PRIMARY_VOLUME_ID else dir.name
      StorageVolumeDescriptor(
        id = id,
        rootCanonicalPath = canonical,
        kind = kind,
        isMounted = volume.isMounted,
      )
    }
  }

  private fun canonicalPathOrAbsolute(file: File): String =
    try {
      file.canonicalPath
    } catch (_: IOException) {
      file.absolutePath
    }

  companion object {
    private const val PRIMARY_VOLUME_ID: String = "primary"

    private fun readAndroidStorageVolumes(appContext: Context): List<RawStorageVolume> {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        return emptyList()
      }
      val storageManager = appContext.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
      return storageManager?.storageVolumes.orEmpty().map { volume ->
        RawStorageVolume(
          id = volume.uuid,
          directory = volume.directory,
          isPrimary = volume.isPrimary,
          isRemovable = volume.isRemovable,
          isMounted = volume.state == Environment.MEDIA_MOUNTED,
        )
      }
    }
  }
}
