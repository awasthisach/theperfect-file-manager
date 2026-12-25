package com.theperfect.feature.vault

import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultRestoreJournalTest {

  private fun tempDir(): File = createTempDirectory("restore-journal-test").toFile()

  @Test
  fun recoverIfNeeded_noJournal_returnsNoPendingRestore() {
    val d = tempDir()
    val journal = VaultRestoreJournal(File(d, "restore_journal.properties"))
    assertEquals(
      VaultRestoreJournal.RecoveryResult.NoPendingRestore,
      journal.recoverIfNeeded(),
    )
  }

  @Test
  fun recoverIfNeeded_interruptedSwap_rollsBackToCompleteOldState() {
    val d = tempDir()
    val db = File(d, "vault.db").apply { writeText("NEW-DB") }
    val dbBak = File(d, "vault.db.restore-bak").apply { writeText("OLD-DB") }
    val env = File(d, "env.properties")
    val envBak = File(d, "env.properties.restore-bak").apply { writeText("OLD-ENV") }
    val inc = File(d, "env.properties.restore-in").apply { writeText("NEW-ENV") }
    val wal = File(d, "vault.db-wal")
    val walBak = File(d, "vault.db-wal.restore-bak").apply { writeText("OLD-WAL") }
    val journalFile = File(d, "restore_journal.properties")
    val journal = VaultRestoreJournal(journalFile)
    journal.write(
      VaultRestoreJournal.Record(
        phase = VaultRestoreJournal.Phase.SWAPPING,
        entries = listOf(
          VaultRestoreJournal.Entry(db, dbBak, hadTarget = true, incoming = null),
          VaultRestoreJournal.Entry(env, envBak, hadTarget = true, incoming = inc),
          VaultRestoreJournal.Entry(wal, walBak, hadTarget = true, incoming = null),
        ),
      ),
    )

    val result = journal.recoverIfNeeded()

    assertEquals(VaultRestoreJournal.RecoveryResult.RecoveredRolledBack, result)
    assertEquals("OLD-DB", db.readText())
    assertEquals("OLD-ENV", env.readText())
    assertEquals("OLD-WAL", wal.readText())
    assertFalse(dbBak.exists())
    assertFalse(envBak.exists())
    assertFalse(walBak.exists())
    assertFalse(inc.exists())
    assertFalse(journalFile.exists())
  }

  @Test
  fun recoverIfNeeded_missingBackupWithExistingTarget_requiresRecoveryAndPreservesEvidence() {
    val d = tempDir()
    // A present target is ambiguous: it may be the original file or the replacement.
    val target = File(d, "vault.db").apply { writeText("POSSIBLY-NEW-DB") }
    val missingBackup = File(d, "vault.db.restore-bak")
    val incoming = File(d, "vault.db.restore-in").apply { writeText("NEW-INCOMING") }
    val journalFile = File(d, "restore_journal.properties")
    val journal = VaultRestoreJournal(journalFile)
    journal.write(
      VaultRestoreJournal.Record(
        phase = VaultRestoreJournal.Phase.SWAPPING,
        entries = listOf(
          VaultRestoreJournal.Entry(
            target = target,
            bak = missingBackup,
            hadTarget = true,
            incoming = incoming,
          ),
        ),
      ),
    )

    val result = journal.recoverIfNeeded()

    assertTrue("Missing backup must not be reported as a successful rollback", result is VaultRestoreJournal.RecoveryResult.RecoveryRequired)
    assertEquals("POSSIBLY-NEW-DB", target.readText())
    assertTrue("Journal must remain for manual recovery", journalFile.exists())
    assertTrue("Incoming evidence must remain for manual recovery", incoming.exists())
  }

  @Test
  fun recoverIfNeeded_corruptJournalMissingRequiredBackup_preservesRecoveryEvidence() {
    val d = tempDir()
    val db = File(d, "vault.db").apply { writeText("NEW-DB") }
    val journalFile = File(d, "restore_journal.properties").apply {
      writeText(
        """
        schema_version=1
        phase=SWAPPING
        count=1
        entry.0.target=${db.absolutePath}
        entry.0.had_target=true
        """.trimIndent(),
      )
    }

    val result = VaultRestoreJournal(journalFile).recoverIfNeeded()

    assertTrue("Missing required backup must require manual recovery", result is VaultRestoreJournal.RecoveryResult.RecoveryRequired)
    assertEquals("NEW-DB", db.readText())
    assertTrue("Corrupt journal must be preserved", journalFile.exists())
  }

  @Test
  fun recoverIfNeeded_corruptJournalCannotDeleteUnrelatedIncomingPath() {
    val d = tempDir()
    val target = File(d, "vault.db")
    val unrelated = File(d, "user-data.txt").apply { writeText("KEEP") }
    val journalFile = File(d, "restore_journal.properties").apply {
      writeText(
        """
        schema_version=1
        phase=SWAPPING
        count=1
        entry.0.target=${target.absolutePath}
        entry.0.had_target=false
        entry.0.incoming=${unrelated.absolutePath}
        """.trimIndent(),
      )
    }

    val result = VaultRestoreJournal(journalFile).recoverIfNeeded()

    assertTrue("Unexpected incoming path must require manual recovery", result is VaultRestoreJournal.RecoveryResult.RecoveryRequired)
    assertEquals("KEEP", unrelated.readText())
    assertTrue("Corrupt journal must be preserved", journalFile.exists())
  }

  @Test
  fun recoverIfNeeded_committedPhase_discardsOldCopiesAndClearsJournal() {
    val d = tempDir()
    val db = File(d, "vault.db").apply { writeText("NEW-DB") }
    val dbBak = File(d, "vault.db.restore-bak").apply { writeText("OLD-DB") }
    val journalFile = File(d, "restore_journal.properties")
    val journal = VaultRestoreJournal(journalFile)
    journal.write(
      VaultRestoreJournal.Record(
        phase = VaultRestoreJournal.Phase.COMMITTED,
        entries = listOf(
          VaultRestoreJournal.Entry(db, dbBak, hadTarget = true, incoming = null),
        ),
      ),
    )

    val result = journal.recoverIfNeeded()

    assertEquals(VaultRestoreJournal.RecoveryResult.RecoveredCommitted, result)
    assertEquals("NEW-DB", db.readText())
    assertFalse(dbBak.exists())
    assertFalse(journalFile.exists())
  }

  @Test
  fun recoverIfNeeded_moveFailure_preservesJournalAndBackupFiles() {
    val d = tempDir()
    val db = File(d, "vault.db").apply { writeText("NEW-DB") }
    val dbBak = File(d, "vault.db.restore-bak").apply { writeText("OLD-DB") }
    val journalFile = File(d, "restore_journal.properties")
    val journal = VaultRestoreJournal(journalFile)
    journal.write(
      VaultRestoreJournal.Record(
        phase = VaultRestoreJournal.Phase.VERIFYING,
        entries = listOf(
          VaultRestoreJournal.Entry(db, dbBak, hadTarget = true, incoming = null),
        ),
      ),
    )

    val result = journal.recoverIfNeeded { _, _ -> throw IOException("disk error") }

    assertTrue(result is VaultRestoreJournal.RecoveryResult.RecoveryRequired)
    assertTrue(journalFile.exists())
    assertTrue(dbBak.exists())
  }

  @Test
  fun recoverIfNeeded_corruptedJournal_returnsRecoveryRequired() {
    val d = tempDir()
    val journalFile = File(d, "restore_journal.properties").apply { writeText("phase=UNKNOWN\n") }
    val journal = VaultRestoreJournal(journalFile)

    val result = journal.recoverIfNeeded()

    assertTrue(result is VaultRestoreJournal.RecoveryResult.RecoveryRequired)
    assertTrue(journalFile.exists())
  }

  @Test
  fun recoverIfNeeded_preparedPhase_cleansIncomingAndClearsJournal() {
    val d = tempDir()
    val db = File(d, "vault.db").apply { writeText("OLD-DB") }
    val inc = File(d, "vault.db.restore-in").apply { writeText("NEW-DB") }
    val journalFile = File(d, "restore_journal.properties")
    val journal = VaultRestoreJournal(journalFile)
    journal.write(
      VaultRestoreJournal.Record(
        phase = VaultRestoreJournal.Phase.PREPARED,
        entries = listOf(
          VaultRestoreJournal.Entry(db, File(d, "vault.db.restore-bak"), hadTarget = true, incoming = inc),
        ),
      ),
    )

    val result = journal.recoverIfNeeded()

    assertEquals(VaultRestoreJournal.RecoveryResult.RecoveredRolledBack, result)
    assertEquals("OLD-DB", db.readText())
    assertFalse(inc.exists())
    assertFalse(journalFile.exists())
  }

  @Test
  fun recoverIfNeeded_partialRollbackThenRetry_completesSuccessfully() {
    val d = tempDir()
    val db = File(d, "vault.db").apply { writeText("NEW-DB") }
    val dbBak = File(d, "vault.db.restore-bak").apply { writeText("OLD-DB") }
    val env = File(d, "env.properties").apply { writeText("NEW-ENV") }
    val envBak = File(d, "env.properties.restore-bak").apply { writeText("OLD-ENV") }
    val envInc = File(d, "env.properties.restore-in").apply { writeText("NEW-ENV-IN") }
    val journalFile = File(d, "restore_journal.properties")
    val journal = VaultRestoreJournal(journalFile)
    journal.write(
      VaultRestoreJournal.Record(
        phase = VaultRestoreJournal.Phase.SWAPPING,
        entries = listOf(
          VaultRestoreJournal.Entry(db, dbBak, hadTarget = true, incoming = null),
          VaultRestoreJournal.Entry(env, envBak, hadTarget = true, incoming = envInc),
        ),
      ),
    )

    var failDbOnce = true
    val firstAttempt = journal.recoverIfNeeded { src, dst ->
      if (failDbOnce && dst == db) {
        failDbOnce = false
        throw IOException("transient failure on db")
      }
      VaultRestoreSwap.move(src, dst)
    }

    assertTrue("First attempt must preserve journal after partial failure", firstAttempt is VaultRestoreJournal.RecoveryResult.RecoveryRequired)
    assertEquals("OLD-ENV", env.readText())
    assertFalse(envBak.exists())
    assertFalse(envInc.exists())
    assertTrue(dbBak.exists())
    assertTrue(journalFile.exists())
    val persisted = journal.read()
    assertTrue("Entry 1 must be checkpointed rolledBack=true", persisted != null && persisted.entries[1].rolledBack)
    assertFalse("Entry 0 must still be rolledBack=false", persisted!!.entries[0].rolledBack)

    val retryAttempt = journal.recoverIfNeeded()

    assertEquals(VaultRestoreJournal.RecoveryResult.RecoveredRolledBack, retryAttempt)
    assertEquals("OLD-DB", db.readText())
    assertEquals("OLD-ENV", env.readText())
    assertFalse(dbBak.exists())
    assertFalse(journalFile.exists())
  }

  @Test
  fun recoverIfNeeded_corruptRolledBackFlag_returnsRecoveryRequired() {
    val d = tempDir()
    val db = File(d, "vault.db").apply { writeText("OLD-DB") }
    val dbBak = File(d, "vault.db.restore-bak").apply { writeText("OLD-DB") }
    val journalFile = File(d, "restore_journal.properties").apply {
      writeText(
        """
        schema_version=1
        phase=SWAPPING
        count=1
        entry.0.target=${db.absolutePath}
        entry.0.had_target=true
        entry.0.bak=${dbBak.absolutePath}
        entry.0.rolled_back=maybe
        """.trimIndent(),
      )
    }

    val result = VaultRestoreJournal(journalFile).recoverIfNeeded()

    assertTrue(result is VaultRestoreJournal.RecoveryResult.RecoveryRequired)
    assertTrue(journalFile.exists())
    assertTrue(dbBak.exists())
  }

  @Test
  fun recoverIfNeeded_clearFailure_returnsRecoveryRequiredAndRetrySucceeds() {
    val d = tempDir()
    val db = File(d, "vault.db").apply { writeText("NEW-DB") }
    val dbBak = File(d, "vault.db.restore-bak").apply { writeText("OLD-DB") }
    val journalFile = File(d, "restore_journal.properties")
    var allowDelete = false
    val journal = VaultRestoreJournal(journalFile) { file ->
      if (allowDelete) file.delete() else false
    }
    journal.write(
      VaultRestoreJournal.Record(
        phase = VaultRestoreJournal.Phase.VERIFYING,
        entries = listOf(VaultRestoreJournal.Entry(db, dbBak, hadTarget = true, incoming = null)),
      ),
    )

    val first = journal.recoverIfNeeded()
    assertTrue("Failed journal delete must return RecoveryRequired", first is VaultRestoreJournal.RecoveryResult.RecoveryRequired)
    assertEquals("OLD-DB", db.readText())
    assertTrue(journalFile.exists())

    allowDelete = true
    val retry = journal.recoverIfNeeded()
    assertEquals(VaultRestoreJournal.RecoveryResult.RecoveredRolledBack, retry)
    assertEquals("OLD-DB", db.readText())
    assertFalse(journalFile.exists())
  }

  @Test
  fun recoverIfNeeded_newTargetWithoutHadTarget_removesPlacedTarget() {
    val d = tempDir()
    val blobs = File(d, "blobs").apply {
      mkdirs()
      File(this, "new.bin").writeText("NEW-BLOB")
    }
    val inc = File(d, "blobs.restore-in").apply { mkdirs() }
    val journalFile = File(d, "restore_journal.properties")
    val journal = VaultRestoreJournal(journalFile)
    journal.write(
      VaultRestoreJournal.Record(
        phase = VaultRestoreJournal.Phase.SWAPPING,
        entries = listOf(VaultRestoreJournal.Entry(blobs, bak = null, hadTarget = false, incoming = inc)),
      ),
    )

    val result = journal.recoverIfNeeded()

    assertEquals(VaultRestoreJournal.RecoveryResult.RecoveredRolledBack, result)
    assertFalse(blobs.exists())
    assertFalse(inc.exists())
    assertFalse(journalFile.exists())
  }
}
