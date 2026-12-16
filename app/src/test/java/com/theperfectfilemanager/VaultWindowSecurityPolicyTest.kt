package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static source checks for AUD-03 (Vault window security and visibility sync).
 *
 * These guard the wiring in AppShell.kt against regressions. They do NOT prove runtime behaviour;
 * screenshot blocking (FLAG_SECURE), BiometricPrompt and lifecycle timing need an on-device test.
 */
class VaultWindowSecurityPolicyTest {

  private fun appShellSource(): String {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val file = listOf(
      File(cwd, "src/main/java/com/theperfectfilemanager/AppShell.kt"),
      File(cwd, "app/src/main/java/com/theperfectfilemanager/AppShell.kt"),
    ).firstOrNull { it.exists() }
      ?: error("AppShell.kt not found (cwd=${cwd.absolutePath})")
    return file.readText()
  }

  /** Returns the text of the top-level function [name] (from its signature to the next top-level `}`). */
  private fun functionBody(source: String, signature: String): String {
    val start = source.indexOf(signature)
    require(start >= 0) { "Signature not found: $signature" }
    val end = source.indexOf("\n}\n", start)
    require(end > start) { "Function end not found for: $signature" }
    return source.substring(start, end)
  }

  @Test
  fun flagSecureIsOwnedByAppShellNotOnlyTheVaultTab() {
    val source = appShellSource()
    val shell = functionBody(source, "fun ThePerfectAppShell(")
    val vaultDestination = functionBody(source, "private fun VaultDestination(")

    assertTrue(
      "ThePerfectAppShell must apply FLAG_SECURE so the Browser's unlocked vault section is protected",
      shell.contains("WindowManager.LayoutParams.FLAG_SECURE"),
    )
    assertTrue(
      "FLAG_SECURE must be tied to vault unlock state, not only to the Vault route",
      shell.contains("shouldSecureWindow = isVaultUnlocked || isVaultRouteActive"),
    )
    assertFalse(
      "VaultDestination must not own FLAG_SECURE (it would be cleared on navigation away)",
      vaultDestination.contains("WindowManager.LayoutParams.FLAG_SECURE"),
    )
  }

  @Test
  fun browserVaultVisibilityIsSyncedAtShellLevelNotInsideBrowserTab() {
    val source = appShellSource()
    val shell = functionBody(source, "fun ThePerfectAppShell(")
    val browserDestination = functionBody(source, "private fun BrowserDestination(")

    assertTrue(
      "updateVaultVisibility must run from ThePerfectAppShell so it fires for every tab",
      shell.contains("browserViewModel.updateVaultVisibility("),
    )
    assertFalse(
      "BrowserDestination is unmounted off-tab, so it must not own the vault visibility sync",
      browserDestination.contains("updateVaultVisibility("),
    )
  }

  @Test
  fun vaultIdleLockIsCheckedOnResumeAtShellLevel() {
    val source = appShellSource()
    val shell = functionBody(source, "fun ThePerfectAppShell(")

    assertTrue(
      "ThePerfectAppShell must observe ON_RESUME and refresh vault state (idle auto-lock)",
      shell.contains("Lifecycle.Event.ON_RESUME") &&
        shell.contains("vaultViewModel.refreshState()"),
    )
  }

  @Test
  fun decryptedPreviewIsClosedOnStopAndDialogsAreSecure() {
    val source = appShellSource()
    val shell = functionBody(source, "fun ThePerfectAppShell(")
    assertTrue(
      "ThePerfectAppShell must close the decrypted preview on ON_STOP",
      shell.contains("Lifecycle.Event.ON_STOP") && shell.contains("vaultViewModel.closeItemPreview()"),
    )

    val vaultScreen = listOf(
      File("src/main/java/com/theperfectfilemanager/VaultScreen.kt"),
      File("app/src/main/java/com/theperfectfilemanager/VaultScreen.kt"),
    ).firstOrNull { it.exists() }?.readText() ?: error("VaultScreen.kt not found")
    val secureDialogs = vaultScreen.split("SecureFlagPolicy.SecureOn").size - 1
    assertTrue(
      "Both Vault AlertDialogs must set SecureFlagPolicy.SecureOn (found $secureDialogs)",
      secureDialogs >= 2,
    )
  }
}
