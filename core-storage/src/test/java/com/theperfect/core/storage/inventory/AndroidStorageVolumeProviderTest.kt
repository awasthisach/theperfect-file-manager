package com.theperfect.core.storage.inventory

import android.os.Build
import com.theperfect.core.model.search.AllFilesAccessGate
import com.theperfect.core.model.search.AllFilesAccessStatus
import com.theperfect.core.model.search.StorageVolumeKind
import com.theperfect.core.storage.permission.AndroidAllFilesAccessGate
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AndroidStorageVolumeProviderTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun getVolumes_whenGranted_returnsFullVolumeRootsForInternalAndRemovableSd() {
    val internalRoot = tempFolder.newFolder("emulated_0")
    val sdRoot = tempFolder.newFolder("sdcard_ABCD")

    val provider = AndroidStorageVolumeProvider(
      permissionGate = AllFilesAccessGate { AllFilesAccessStatus.GRANTED },
      volumeSource = {
        listOf(
          RawStorageVolume(
            id = null,
            directory = internalRoot,
            isPrimary = true,
            isRemovable = false,
            isMounted = true,
          ),
          RawStorageVolume(
            id = "ABCD-1234",
            directory = sdRoot,
            isPrimary = false,
            isRemovable = true,
            isMounted = true,
          ),
          RawStorageVolume(
            id = "EJECTED-9999",
            directory = null,
            isPrimary = false,
            isRemovable = true,
            isMounted = false,
          ),
        )
      },
    )

    val volumes = provider.getVolumes()
    assertEquals(2, volumes.size)

    assertEquals("primary", volumes[0].id)
    assertEquals(internalRoot.canonicalPath, volumes[0].rootCanonicalPath)
    assertEquals(StorageVolumeKind.INTERNAL, volumes[0].kind)
    assertTrue(volumes[0].isMounted)

    assertEquals("ABCD-1234", volumes[1].id)
    assertEquals(sdRoot.canonicalPath, volumes[1].rootCanonicalPath)
    assertEquals(StorageVolumeKind.REMOVABLE_SD, volumes[1].kind)
    assertTrue(volumes[1].isMounted)
  }

  @Test
  fun getVolumes_whenPermissionRequiredOrNotSupported_returnsEmptyListWithoutReadingVolumes() {
    val internalRoot = tempFolder.newFolder("internal_root")
    val sourceReads = AtomicInteger(0)
    var status = AllFilesAccessStatus.REQUIRED

    val provider = AndroidStorageVolumeProvider(
      permissionGate = AllFilesAccessGate { status },
      volumeSource = {
        sourceReads.incrementAndGet()
        listOf(
          RawStorageVolume(
            id = "primary",
            directory = internalRoot,
            isPrimary = true,
            isRemovable = false,
            isMounted = true,
          )
        )
      },
    )

    assertTrue(provider.getVolumes().isEmpty())
    assertEquals(0, sourceReads.get())

    status = AllFilesAccessStatus.NOT_SUPPORTED
    assertTrue(provider.getVolumes().isEmpty())
    assertEquals(0, sourceReads.get())

    status = AllFilesAccessStatus.GRANTED
    val grantedVolumes = provider.getVolumes()
    assertEquals(1, sourceReads.get())
    assertEquals(1, grantedVolumes.size)
    assertEquals(internalRoot.canonicalPath, grantedVolumes.first().rootCanonicalPath)
  }

  @Test
  fun androidAllFilesAccessGate_reportsNotSupportedBelowApi30_andChecksManagerOnApi30Plus() {
    var managerCheckCalled = false
    val api26Gate = AndroidAllFilesAccessGate(
      sdkIntProvider = { Build.VERSION_CODES.O },
      externalStorageManagerCheck = {
        managerCheckCalled = true
        true
      },
    )
    assertEquals(AllFilesAccessStatus.NOT_SUPPORTED, api26Gate.currentStatus())
    assertFalse("API 26-29 must not call isExternalStorageManager()", managerCheckCalled)

    val api29Gate = AndroidAllFilesAccessGate(
      sdkIntProvider = { Build.VERSION_CODES.Q },
      externalStorageManagerCheck = { true },
    )
    assertEquals(AllFilesAccessStatus.NOT_SUPPORTED, api29Gate.currentStatus())

    val api30DeniedGate = AndroidAllFilesAccessGate(
      sdkIntProvider = { Build.VERSION_CODES.R },
      externalStorageManagerCheck = { false },
    )
    assertEquals(AllFilesAccessStatus.REQUIRED, api30DeniedGate.currentStatus())

    val api30GrantedGate = AndroidAllFilesAccessGate(
      sdkIntProvider = { Build.VERSION_CODES.R },
      externalStorageManagerCheck = { true },
    )
    assertEquals(AllFilesAccessStatus.GRANTED, api30GrantedGate.currentStatus())
  }
}
