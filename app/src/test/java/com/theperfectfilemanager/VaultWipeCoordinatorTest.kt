package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultWipeCoordinatorTest {
  @get:Rule
  val temp = TemporaryFolder()

  private data class Fixture(
    val root: File,
    val intent: File,
    val database: File,
    val blobs: File,
    val security: File,
    val backupStaging: File,
    val backupPending: File,
    val restoreStaging: File,
    val restoreJournal: File,
    val envelopes: File,
    val lockout: File,
  )

  private fun fixture(): Fixture {
    val root = temp.newFolder()
    val security = File(root, "no_backup/vault_security").apply { mkdirs() }
    val database = File(root, "databases/the_perfect_vault.db").apply {
      parentFile!!.mkdirs()
      writeText("encrypted-db")
    }
    listOf("-wal", "-shm", "-journal", ".restore-bak", ".restore-in").forEach {
      File(database.path + it).writeText("sidecar")
    }
    val blobs = File(root, "files/vault").apply { mkdirs() }
    File(blobs, "blob.bin").writeText("encrypted-blob")
    val backupStaging = File(root, "cache/vault_backup_staging").apply { mkdirs() }
    File(backupStaging, "snapshot.tmp").writeText("snapshot")
    val backupPending = File(root, "cache/vault_backup_pending").apply { mkdirs() }
    File(backupPending, "pending.bin").writeText("pending")
    val restoreStaging = File(root, "cache/vault_restore_staging").apply { mkdirs() }
    File(restoreStaging, "restore.tmp").writeText("restore")
    val restoreJournal = File(security, "restore_journal.properties").apply { writeText("journal") }
    val envelopes = File(security, "key_envelopes.properties").apply { writeText("envelope") }
    val lockout = File(security, "lockout_state.properties").apply { writeText("lockout") }
    File(security, ".restore_journal.properties.tmp").writeText("journal-temp")
    File(security, ".key_envelopes.properties.tmp").writeText("envelope-temp")
    File(security, ".lockout_state.properties.tmp").writeText("lockout-temp")
    File(security, "vault-wipe-stale.tmp").writeText("incomplete-intent-temp")
    return Fixture(
      root = root,
      intent = File(security, "wipe_intent.properties"),
      database = database,
      blobs = blobs,
      security = security,
      backupStaging = backupStaging,
      backupPending = backupPending,
      restoreStaging = restoreStaging,
      restoreJournal = restoreJournal,
      envelopes = envelopes,
      lockout = lockout,
    )
  }

  private fun coordinator(
    f: Fixture,
    events: MutableList<String> = mutableListOf(),
    quiesce: () -> Boolean = { events += "quiesce"; true },
    delete: ((File) -> Boolean)? = null,
    sync: (File) -> Unit = { events += "sync-directory" },
  ) = VaultWipeCoordinator(
    wipeIntentFile = f.intent,
    databaseFile = f.database,
    blobsDir = f.blobs,
    securityDir = f.security,
    backupStagingDir = f.backupStaging,
    backupPendingDir = f.backupPending,
    restoreStagingDir = f.restoreStaging,
    restoreJournalFile = f.restoreJournal,
    envelopeFile = f.envelopes,
    lockoutFile = f.lockout,
    withSessionGate = { action -> events += "session-gate"; action() },
    withRestoreLock = { action -> events += "restore-lock"; action() },
    quiesceBackupExport = quiesce,
    resumeBackupExport = { events += "resume" },
    resetVaultKeys = { events += "reset-keys" },
    deletePath = delete,
    syncDirectoryOverride = sync,
  )

  @Test
  fun wipe_removesDatabaseSidecarsBlobsStagingAndSecurityMaterial_beforeClearingIntent() {
    val f = fixture()
    val events = mutableListOf<String>()

    val result = coordinator(f, events).wipe()

    assertEquals(VaultWipeCoordinator.Result.Success, result)
    assertFalse(f.database.exists())
    listOf("-wal", "-shm", "-journal", ".restore-bak", ".restore-in").forEach {
      assertFalse(File(f.database.path + it).exists())
    }
    assertFalse(f.blobs.exists())
    assertFalse(f.backupStaging.exists())
    assertFalse(f.backupPending.exists())
    assertFalse(f.restoreStaging.exists())
    assertFalse(f.restoreJournal.exists())
    assertFalse(f.envelopes.exists())
    assertFalse(f.lockout.exists())
    assertFalse(File(f.security, ".restore_journal.properties.tmp").exists())
    assertFalse(File(f.security, ".key_envelopes.properties.tmp").exists())
    assertFalse(File(f.security, ".lockout_state.properties.tmp").exists())
    assertFalse(File(f.security, "vault-wipe-stale.tmp").exists())
    assertFalse(f.intent.exists())
    assertEquals("sync-directory", events.first())
    assertTrue(events.indexOf("restore-lock") < events.indexOf("quiesce"))
    assertTrue(events.indexOf("quiesce") < events.indexOf("session-gate"))
    assertTrue(events.indexOf("quiesce") < events.indexOf("reset-keys"))
    assertTrue(events.count { it == "sync-directory" } >= 2)
    assertEquals("sync-directory", events[events.lastIndex - 1])
    assertEquals("resume", events.last())
  }

  @Test
  fun failedDeletion_keepsDurableIntent_andNeverReportsSuccess() {
    val f = fixture()
    var failedOnce = false
    val wipe = coordinator(f, delete = { file ->
      if (file == f.blobs && !failedOnce) {
        failedOnce = true
        false
      } else {
        file.deleteRecursively() || !file.exists()
      }
    })

    val result = wipe.wipe()

    assertTrue(result is VaultWipeCoordinator.Result.Failed)
    assertTrue(f.intent.isFile)
    assertTrue(f.blobs.exists())
  }

  @Test
  fun startupRecovery_retriesAnInterruptedWipe_idempotently() {
    val f = fixture()
    val first = coordinator(f, delete = { file ->
      if (file == f.restoreStaging) false else file.deleteRecursively() || !file.exists()
    })

    assertTrue(first.wipe() is VaultWipeCoordinator.Result.Failed)
    assertTrue(f.intent.isFile)

    val second = coordinator(f)
    assertEquals(
      VaultWipeCoordinator.Result.Success,
      second.recoverPendingWipeIfNeeded(),
    )
    assertFalse(f.intent.exists())
    assertFalse(f.database.exists())
    assertFalse(f.blobs.exists())
  }

  @Test
  fun backupExportMustBeQuiescedBeforeAnyVaultPathIsDeleted() {
    val f = fixture()
    val events = mutableListOf<String>()
    val wipe = coordinator(f, events, quiesce = { events += "quiesce"; false })

    val result = wipe.wipe()

    assertTrue(result is VaultWipeCoordinator.Result.Failed)
    assertTrue(f.database.exists())
    assertTrue(f.blobs.exists())
    assertTrue(f.intent.isFile)
    assertFalse(events.contains("reset-keys"))
  }

  @Test
  fun wipe_removesSymlinkWithoutFollowingItOutsideVaultDirectory() {
    val f = fixture()
    val external = File(f.root, "external").apply { mkdirs() }
    val externalSecret = File(external, "must-survive.txt").apply { writeText("outside") }
    f.blobs.deleteRecursively()
    java.nio.file.Files.createSymbolicLink(f.blobs.toPath(), external.toPath())
    assertTrue(java.nio.file.Files.isSymbolicLink(f.blobs.toPath()))
    assertTrue(externalSecret.isFile)

    val result = coordinator(f).wipe()

    assertEquals(VaultWipeCoordinator.Result.Success, result)
    assertFalse(java.nio.file.Files.exists(f.blobs.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
    assertTrue(externalSecret.isFile)
    assertEquals("outside", externalSecret.readText())
  }


  @Test
  fun markerDirectorySyncFailure_keepsIntentAndBlocksDestructiveWork() {
    val f = fixture()
    val events = mutableListOf<String>()
    val wipe = coordinator(
      f,
      events,
      sync = { throw java.io.IOException("injected directory fsync failure") },
    )

    val result = wipe.wipe()

    assertTrue(result is VaultWipeCoordinator.Result.Failed)
    assertTrue(f.intent.isFile)
    assertTrue(f.database.isFile)
    assertTrue(f.blobs.isDirectory)
    assertTrue(events.contains("session-gate"))
    assertFalse(events.contains("quiesce"))
    assertFalse(events.contains("reset-keys"))
  }


  @Test
  fun dataDirectorySyncFailure_keepsIntentAndPreventsKeyDestruction() {
    val f = fixture()
    var syncCount = 0
    val wipe = coordinator(
      f,
      sync = {
        syncCount += 1
        if (syncCount == 2) throw java.io.IOException("injected data directory fsync failure")
      },
    )

    val result = wipe.wipe()

    assertTrue(result is VaultWipeCoordinator.Result.Failed)
    assertTrue(f.intent.isFile)
    assertFalse(f.database.exists())
    assertTrue(f.blobs.isDirectory)
  }

}
