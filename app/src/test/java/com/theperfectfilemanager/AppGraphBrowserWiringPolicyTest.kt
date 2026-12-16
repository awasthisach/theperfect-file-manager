package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static composition-root regression checks for Item B3.
 *
 * These checks prove source wiring only; SAF, storage permissions, and Vault isolation still
 * require runtime and physical-device verification.
 */
class AppGraphBrowserWiringPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "app/src").exists()) cwd else cwd.parentFile
  }

  @Test
  fun browserViewModel_isCreatedByAppGraphAndPassedIntoAppShell() {
    val root = repoRoot()
    val appGraph = File(root, "app/src/main/java/com/theperfectfilemanager/AppGraph.kt").readText()
    val mainActivity = File(root, "app/src/main/java/com/theperfectfilemanager/MainActivity.kt").readText()
    val retainedOwner = File(
      root,
      "app/src/main/java/com/theperfectfilemanager/MainActivityViewModel.kt",
    ).readText()

    assertTrue("AppGraph must expose the BrowserUiViewModel factory",
      appGraph.contains("fun createBrowserViewModel(): BrowserUiViewModel"))
    assertTrue("Browser factory must use the shared all-files access gate",
      appGraph.contains("allFilesAccessGate = allFilesAccessGate"))
    assertTrue("Browser factory must use the shared storage volume provider",
      appGraph.contains("storageVolumeProvider = storageVolumeProvider"))
    assertTrue("Browser factory must exclude the Vault blob directory",
      appGraph.contains("add(vaultBlobsDir.canonicalPath)"))
    assertTrue("Browser factory must exclude the Vault security directory",
      appGraph.contains("add(securityDir.canonicalPath)"))
    assertTrue(
      "Browser factory must exclude the Vault database directory",
      Regex(
        """appContext\.getDatabasePath\("the_perfect_vault\.db"\)\s*\.parentFile\s*\?\.canonicalPath\s*\?\.let\(::add\)""",
      ).containsMatchIn(appGraph),
    )
    assertTrue("Retained owner must store the Browser ViewModel created by AppGraph",
      retainedOwner.contains(
        "val browserViewModel: BrowserUiViewModel = appGraph.createBrowserViewModel()",
      ))
    assertTrue("MainActivity must pass the retained browser ViewModel to AppShell",
      mainActivity.contains("browserViewModel = retainedState.browserViewModel"))
  }
}
