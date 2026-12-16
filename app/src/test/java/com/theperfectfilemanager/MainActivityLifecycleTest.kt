package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivityLifecycleTest {

  @Test
  fun activityRetainsVaultOwnerAcrossConfigurationChangesAndClosesItWhenCleared() {
    val root = repoRoot()
    val activitySource = File(
      root,
      "app/src/main/java/com/theperfectfilemanager/MainActivity.kt",
    ).readText()
    val ownerFile = File(
      root,
      "app/src/main/java/com/theperfectfilemanager/MainActivityViewModel.kt",
    )
    val ownerSource = if (ownerFile.exists()) ownerFile.readText() else ""
    val lifecycleSource = "$activitySource\n$ownerSource"

    assertTrue(
      "MainActivity must get its shared app and vault state from an activity-retained owner",
      activitySource.contains("ViewModelProvider"),
    )
    assertTrue(
      "The retained owner must close the Vault UI coroutine scope and session when cleared",
      ownerSource.contains("onCleared") && ownerSource.contains("vaultViewModel.close()"),
    )
    assertFalse(
      "Activity destruction must not skip cleanup only for configuration changes",
      lifecycleSource.contains("!isChangingConfigurations"),
    )
  }

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }
}
