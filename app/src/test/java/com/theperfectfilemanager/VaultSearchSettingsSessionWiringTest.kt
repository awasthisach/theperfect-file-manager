package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultSearchSettingsSessionWiringTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "app/src").exists()) cwd else cwd.parentFile
  }

  @Test
  fun searchAndSettings_followTheActiveVaultSessionAndUnwireOnLock() {
    val root = repoRoot()
    val mainActivity = File(root, "app/src/main/java/com/theperfectfilemanager/MainActivity.kt").readText()
    val appShell = File(root, "app/src/main/java/com/theperfectfilemanager/AppShell.kt").readText()
    val appGraph = File(root, "app/src/main/java/com/theperfectfilemanager/AppGraph.kt").readText()

    assertFalse(
      "MainActivity must not permanently create Search with a null session",
      mainActivity.contains("createSearchViewModel(session = null)"),
    )
    assertFalse(
      "MainActivity must not permanently create Settings with a null session",
      mainActivity.contains("createSettingsViewModel(\n      session = null"),
    )
    assertTrue(
      "AppShell must observe the active Vault session generation",
      appShell.contains("vaultSessionController.sessionGeneration"),
    )
    assertTrue(
      "AppShell must create both index ViewModels from the active session",
      appShell.contains("createSearchViewModel(session = session)") &&
        appShell.contains("createSettingsViewModel(\n            session = session"),
    )
    assertTrue(
      "AppGraph must bind index-store operations to the active session before exposing them",
      appGraph.contains("session?.let(::sessionBoundIndexStores)"),
    )
    assertTrue(
      "Settings must reuse Search's controller so both operate under one store-scoped mutex",
      appShell.contains("sharedIndexController = activeSearchViewModel.indexController") &&
        appGraph.contains("sharedIndexController: ResumableIndexController?") &&
        appGraph.contains("indexController = sharedIndexController ?: if (allStoresPresent)"),
    )
    assertTrue(
      "AppShell must switch to an unwired Search ViewModel when no session is active",
      appShell.contains("createUnwiredSearchViewModel()"),
    )
    assertTrue(
      "AppShell must switch Settings to a null-session ViewModel when locked",
      appShell.contains("createSettingsViewModel(session = null"),
    )
  }
}
