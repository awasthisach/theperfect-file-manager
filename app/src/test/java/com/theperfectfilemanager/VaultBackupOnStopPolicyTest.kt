package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression checks for B1: launching SAF CreateDocument triggers ON_STOP, which must still
 * lock the vault (AUD-02) while manual backup export stages its encrypted archive beforehand.
 */
class VaultBackupOnStopPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "app/src").exists()) cwd else cwd.parentFile
  }

  @Test
  fun appShell_preservesOnStopLock_andDoesNotExportAfterDocumentPickerReturns() {
    val root = repoRoot()
    val appShell = File(root, "app/src/main/java/com/theperfectfilemanager/AppShell.kt").readText()
    val appGraph = File(root, "app/src/main/java/com/theperfectfilemanager/AppGraph.kt").readText()

    // AUD-02 must remain intact: ON_STOP still closes preview and locks vault.
    assertTrue(
      "ON_STOP must continue closing item preview",
      appShell.contains("vaultViewModel.closeItemPreview()"),
    )
    assertTrue(
      "ON_STOP must continue locking the vault",
      appShell.contains("vaultViewModel.lock()"),
    )

    // The post-picker CreateDocument callback must NOT call vaultBackupService.exportTo directly,
    // because ON_STOP has already wiped the unlocked vault session key.
    assertFalse(
      "AppShell must not invoke vaultBackupService.exportTo after CreateDocument returns",
      appShell.contains("appGraph.vaultBackupService.exportTo("),
    )

    // AppShell must not swallow CancellationException via runCatching around backup export.
    assertFalse(
      "AppShell backup callback must not swallow errors/cancellation with runCatching",
      Regex("""val ok = .*runCatching\s*\{[\s\S]*?vaultBackupService""").containsMatchIn(appShell),
    )

    // AppGraph must wire the dedicated coordinator using a sibling pending directory.
    assertTrue(
      "AppGraph must expose vaultBackupExportCoordinator",
      appGraph.contains("val vaultBackupExportCoordinator: VaultBackupExportCoordinator"),
    )
    assertTrue(
      "AppGraph must stage pending encrypted backups outside vault_backup_staging",
      appGraph.contains("vault_backup_pending"),
    )

    // AppShell must stage before launching CreateDocument and flush/discard on return.
    assertTrue(
      "AppShell must stage backup before launching CreateDocument",
      appShell.contains("vaultBackupExportCoordinator.stageBackup()"),
    )
    assertTrue(
      "AppShell must flush pending backup to the chosen SAF Uri",
      appShell.contains("vaultBackupExportCoordinator.flushPendingTo"),
    )
    assertTrue(
      "AppShell must discard pending backup when user cancels CreateDocument",
      appShell.contains("vaultBackupExportCoordinator.discardPending()"),
    )
    assertTrue(
      "AppShell must sweep orphaned pending backups on startup",
      appShell.contains("vaultBackupExportCoordinator.discardOrphans()"),
    )
  }
}
