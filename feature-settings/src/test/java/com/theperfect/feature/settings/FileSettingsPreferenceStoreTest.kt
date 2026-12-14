package com.theperfect.feature.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileSettingsPreferenceStoreTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun autoLockTimeout_persistsAcrossStoreRecreation_roundTripForAllOptions() {
    val prefsFile = File(tempFolder.newFolder("settings_prefs"), "app_settings.properties")

    // Fresh store without file returns default (5 minutes).
    assertEquals(VaultAutoLockTimeout.FIVE_MINUTES, FileSettingsPreferenceStore(prefsFile).readAutoLockTimeout())

    for (option in VaultAutoLockTimeout.entries) {
      val writerStore = FileSettingsPreferenceStore(prefsFile)
      writerStore.writeAutoLockTimeout(option)

      // Recreate store instance from disk and verify persisted round-trip value.
      val recreatedStore = FileSettingsPreferenceStore(prefsFile)
      assertEquals(
        "Persisted timeout ${option.minutes}m must survive store recreation",
        option,
        recreatedStore.readAutoLockTimeout(),
      )
    }
  }

  @Test
  fun corruptedOrUnsupportedStoredValue_fallsBackSafelyToDefault() {
    val prefsFile = File(tempFolder.newFolder("settings_corrupt"), "app_settings.properties")
    prefsFile.writeText("vault_auto_lock_minutes=999\n")
    assertEquals(VaultAutoLockTimeout.DEFAULT, FileSettingsPreferenceStore(prefsFile).readAutoLockTimeout())

    prefsFile.writeText("vault_auto_lock_minutes=not_a_number\n")
    assertEquals(VaultAutoLockTimeout.DEFAULT, FileSettingsPreferenceStore(prefsFile).readAutoLockTimeout())
  }
}
