package com.theperfect.feature.vault

import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultRestoreSwapTest {
  private fun dir(): File = createTempDirectory("swap-test").toFile()

  @Test
  fun swap_replacesLiveFile_andKeepsOldCopyUntilDiscarded() {
    val d = dir()
    val liveDb = File(d, "vault.db").apply { writeText("old-db") }
    val newDb = File(d, "new.db").apply { writeText("new-db") }
    val outcome = VaultRestoreSwap().swap(listOf(VaultRestoreSwap.Replacement(liveDb, newDb)))
    assertEquals("new-db", liveDb.readText())
    assertFalse(newDb.exists())
    assertTrue(File(d, "vault.db.restore-bak").exists())
    outcome.discardOldCopies()
    assertFalse(File(d, "vault.db.restore-bak").exists())
  }

  @Test
  fun swap_withMissingTarget_placesIncoming() {
    val d = dir()
    val target = File(d, "fresh.db")
    val incoming = File(d, "in.db").apply { writeText("x") }
    VaultRestoreSwap().swap(listOf(VaultRestoreSwap.Replacement(target, incoming)))
    assertEquals("x", target.readText())
  }

  @Test
  fun revert_restoresOriginal() {
    val d = dir()
    val liveDb = File(d, "vault.db").apply { writeText("old-db") }
    val newDb = File(d, "new.db").apply { writeText("new-db") }
    val outcome = VaultRestoreSwap().swap(listOf(VaultRestoreSwap.Replacement(liveDb, newDb)))
    outcome.revert()
    assertEquals("old-db", liveDb.readText())
  }

  @Test
  fun failureMidway_rollsBackEverything() {
    val d = dir()
    val liveDb = File(d, "vault.db").apply { writeText("old-db") }
    val newDb = File(d, "new.db").apply { writeText("new-db") }
    val badTarget = File(d, "missing-parent/envelope.properties")
    val newEnv = File(d, "env.properties").apply { writeText("env") }
    var thrown = false
    try {
      VaultRestoreSwap().swap(
        listOf(
          VaultRestoreSwap.Replacement(liveDb, newDb),
          VaultRestoreSwap.Replacement(badTarget, newEnv),
        ),
      )
    } catch (_: VaultRestoreException) {
      thrown = true
    }
    assertTrue(thrown)
    assertEquals("old-db", liveDb.readText())
    assertFalse(File(d, "vault.db.restore-bak").exists())
  }

  @Test
  fun rollbackFailure_attemptsRemainingFilesAndThrowsWithBackupsPreserved() {
    val d = dir()
    val liveDb = File(d, "vault.db").apply { writeText("old-db") }
    val liveEnv = File(d, "env.properties").apply { writeText("old-env") }
    val newDb = File(d, "new.db").apply { writeText("new-db") }
    val newEnv = File(d, "new.env").apply { writeText("new-env") }
    val swap = VaultRestoreSwap { src, dst ->
      // Fail only when attempting to restore env.properties from its backup.
      if (src.name == "env.properties.restore-bak" && dst.name == "env.properties") {
        throw java.io.IOException("simulated rollback move failure")
      }
      VaultRestoreSwap.move(src, dst)
    }

    val outcome = swap.swap(
      listOf(
        VaultRestoreSwap.Replacement(liveDb, newDb),
        VaultRestoreSwap.Replacement(liveEnv, newEnv),
      ),
    )

    var rollbackErr: VaultRollbackFailedException? = null
    try {
      outcome.revert()
    } catch (e: VaultRollbackFailedException) {
      rollbackErr = e
    }
    assertTrue("Expected VaultRollbackFailedException", rollbackErr != null)
    // liveDb must STILL be restored even though liveEnv restore failed (best-effort per step).
    assertEquals("old-db", liveDb.readText())
    // Failed backup must remain preserved on disk.
    assertTrue(File(d, "env.properties.restore-bak").exists())
  }

  @Test
  fun swap_whenIncomingMissing_throwsWithoutTouchingLiveTarget() {
    val d = dir()
    val liveDb = File(d, "vault.db").apply { writeText("old-db") }
    val missingIncoming = File(d, "does-not-exist.db")
    var thrown = false
    try {
      VaultRestoreSwap().swap(listOf(VaultRestoreSwap.Replacement(liveDb, missingIncoming)))
    } catch (_: IllegalArgumentException) {
      thrown = true
    }
    assertTrue(thrown)
    assertEquals("old-db", liveDb.readText())
    assertFalse(File(d, "vault.db.restore-bak").exists())
  }

  @Test
  fun swap_whenBackupAlreadyExists_throwsAndPreservesBothFiles() {
    val d = dir()
    val liveDb = File(d, "vault.db").apply { writeText("live-db") }
    val staleBak = File(d, "vault.db.restore-bak").apply { writeText("stale-bak") }
    val newDb = File(d, "new.db").apply { writeText("new-db") }
    var thrown = false
    try {
      VaultRestoreSwap().swap(listOf(VaultRestoreSwap.Replacement(liveDb, newDb)))
    } catch (_: VaultRestoreException) {
      thrown = true
    }
    assertTrue(thrown)
    assertEquals("live-db", liveDb.readText())
    assertEquals("stale-bak", staleBak.readText())
    assertTrue(newDb.exists())
  }
}
