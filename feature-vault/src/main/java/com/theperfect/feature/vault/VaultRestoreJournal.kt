package com.theperfect.feature.vault

import com.theperfect.core.security.writeSyncedAtomically
import java.io.File
import java.io.IOException
import java.util.Properties

/**
 * Durable crash-recovery journal written before live vault files are swapped during restore (F-02).
 * Uses `fd.sync()`-backed atomic writes so process death or power loss at any step leaves enough
 * evidence to deterministically recover to either the complete old state or the complete new state.
 */
class VaultRestoreJournal(
  private val journalFile: File,
  private val deleteJournalFn: (File) -> Boolean = File::delete,
) {
  enum class Phase {
    PREPARED,
    SWAPPING,
    VERIFYING,
    ROLLED_BACK,
    COMMITTED,
  }

  data class Entry(
    val target: File,
    val bak: File?,
    val hadTarget: Boolean,
    val incoming: File?,
    val rolledBack: Boolean = false,
  )

  data class Record(
    val phase: Phase,
    val entries: List<Entry>,
  )

  sealed interface RecoveryResult {
    data object NoPendingRestore : RecoveryResult
    data object RecoveredCommitted : RecoveryResult
    data object RecoveredRolledBack : RecoveryResult
    data class RecoveryRequired(val message: String) : RecoveryResult
  }

  @Synchronized
  fun write(record: Record) {
    val props = Properties().apply {
      setProperty(KEY_SCHEMA, "1")
      setProperty(KEY_PHASE, record.phase.name)
      setProperty(KEY_COUNT, record.entries.size.toString())
      record.entries.forEachIndexed { index, entry ->
        setProperty("entry.$index.target", entry.target.absolutePath)
        setProperty("entry.$index.had_target", entry.hadTarget.toString())
        entry.bak?.let { setProperty("entry.$index.bak", it.absolutePath) }
        entry.incoming?.let { setProperty("entry.$index.incoming", it.absolutePath) }
        if (entry.rolledBack) {
          setProperty("entry.$index.rolled_back", "true")
        }
      }
    }
    writeSyncedAtomically(journalFile) { props.store(it, "vault-restore-journal-v1") }
  }

  @Synchronized
  fun read(): Record? {
    if (!journalFile.exists()) return null
    val props = Properties()
    try {
      journalFile.inputStream().use { props.load(it) }
    } catch (_: Exception) {
      return null
    }
    if (props.getProperty(KEY_SCHEMA) != "1") return null
    val phase = props.getProperty(KEY_PHASE)?.let { raw ->
      runCatching { Phase.valueOf(raw) }.getOrNull()
    } ?: return null
    val count = props.getProperty(KEY_COUNT)?.toIntOrNull() ?: return null
    // Restore currently swaps at most five live paths. Bound damaged journals defensively.
    if (count !in 1..MAX_ENTRIES) return null

    val entries = ArrayList<Entry>(count)
    val seenTargets = HashSet<String>(count)
    for (i in 0 until count) {
      val targetPath = props.getProperty("entry.$i.target")?.takeIf { it.isNotBlank() } ?: return null
      val target = File(targetPath)
      if (!target.isAbsolute || target.absolutePath != targetPath) return null
      val targetIdentity = runCatching { target.canonicalPath }.getOrNull() ?: return null
      if (!seenTargets.add(targetIdentity)) return null

      val hadTarget = props.getProperty("entry.$i.had_target")?.toBooleanStrictOrNull() ?: return null
      val bakPath = props.getProperty("entry.$i.bak")
      val incomingPath = props.getProperty("entry.$i.incoming")
      val rolledBackRaw = props.getProperty("entry.$i.rolled_back")
      val rolledBack = if (rolledBackRaw == null) {
        false
      } else {
        rolledBackRaw.toBooleanStrictOrNull() ?: return null
      }

      val bak = if (hadTarget) {
        val expected = targetPath + VaultRestoreSwap.BAK_SUFFIX
        if (bakPath != expected) return null
        File(expected)
      } else {
        if (bakPath != null) return null
        null
      }

      val incoming = if (incomingPath != null) {
        val expected = targetPath + VaultRestoreService.INCOMING_SUFFIX
        if (incomingPath != expected) return null
        File(expected)
      } else {
        null
      }

      entries += Entry(
        target = target,
        bak = bak,
        hadTarget = hadTarget,
        incoming = incoming,
        rolledBack = rolledBack,
      )
    }
    return Record(phase = phase, entries = entries)
  }

  /**
   * Deletes the journal file and returns `true` only when the file is confirmed absent.
   */
  @Synchronized
  fun clear(): Boolean {
    if (!journalFile.exists()) return true
    return deleteJournalFn(journalFile) && !journalFile.exists()
  }

  /**
   * Inspects any incomplete restore journal on startup and recovers deterministically:
   * - [Phase.COMMITTED]: removes old backup copies and incoming temp files, then clears journal.
   * - [Phase.PREPARED]: removes incoming sibling copies and clears the journal; live files
   *   have not yet been swapped.
   * - [Phase.SWAPPING], [Phase.VERIFYING]: restores previous live files from their
   *   `.restore-bak` copies. Each successfully rolled-back entry is checkpointed durably so a
   *   subsequent retry after partial failure does not misreport an already-restored entry as a
   *   missing backup. If a required backup is missing for an un-rolled-back entry, recovery stops
   *   and preserves evidence.
   */
  @Synchronized
  fun recoverIfNeeded(
    moveFn: (File, File) -> Unit = VaultRestoreSwap::move,
  ): RecoveryResult {
    if (!journalFile.exists()) return RecoveryResult.NoPendingRestore
    val record = read()
      ?: return RecoveryResult.RecoveryRequired("Restore journal is corrupted; manual recovery is required.")

    return when (record.phase) {
      Phase.COMMITTED -> {
        val cleanupFailures = mutableListOf<String>()
        record.entries.forEach { entry ->
          entry.bak?.let { bak ->
            if (bak.exists() && !bak.deleteRecursively()) {
              cleanupFailures += bak.name
            }
          }
          entry.incoming?.let { inc ->
            if (inc.exists() && !inc.deleteRecursively()) {
              cleanupFailures += inc.name
            }
          }
        }
        if (cleanupFailures.isNotEmpty()) {
          RecoveryResult.RecoveryRequired("Could not remove committed restore backups: ${cleanupFailures.joinToString()}")
        } else if (!clear()) {
          RecoveryResult.RecoveryRequired("Could not remove completed restore journal.")
        } else {
          RecoveryResult.RecoveredCommitted
        }
      }

      Phase.PREPARED -> {
        // PREPARED is persisted before SWAPPING and before any live target is moved.
        val failures = mutableListOf<String>()
        record.entries.forEach { entry ->
          entry.incoming?.let { incoming ->
            if (incoming.exists() && !incoming.deleteRecursively()) {
              failures += incoming.name
            }
          }
        }
        if (failures.isNotEmpty()) {
          RecoveryResult.RecoveryRequired(
            "Could not clean prepared restore files: ${failures.joinToString()}",
          )
        } else if (!clear()) {
          RecoveryResult.RecoveryRequired("Could not remove prepared restore journal.")
        } else {
          RecoveryResult.RecoveredRolledBack
        }
      }

      Phase.ROLLED_BACK -> {
        if (!clear()) {
          RecoveryResult.RecoveryRequired("Could not remove rolled-back restore journal.")
        } else {
          RecoveryResult.RecoveredRolledBack
        }
      }

      Phase.SWAPPING, Phase.VERIFYING -> {
        val failures = mutableListOf<String>()
        val updatedEntries = record.entries.toMutableList()
        // Roll back in reverse order for deterministic restoration.
        for (index in updatedEntries.indices.reversed()) {
          val entry = updatedEntries[index]
          if (entry.rolledBack) continue
          var entryRollbackSucceeded = true
          var incomingCleanupSucceeded = true
          try {
            val bak = entry.bak
            if (entry.hadTarget && bak != null) {
              if (bak.exists()) {
                if (entry.target.exists() && !entry.target.deleteRecursively()) {
                  throw IOException("Could not remove replaced target: ${entry.target.name}")
                }
                moveFn(bak, entry.target)
              } else {
                // Without the backup, an existing target may be either the original or the
                // replacement. Never claim rollback success without evidence of the old file.
                throw IOException("Required backup is missing; target cannot be verified: ${entry.target.name}")
              }
            } else if (!entry.hadTarget && entry.target.exists()) {
              if (!entry.target.deleteRecursively()) {
                throw IOException("Could not remove newly placed target: ${entry.target.name}")
              }
            }
          } catch (e: Exception) {
            entryRollbackSucceeded = false
            failures += "${entry.target.name}: ${e.message ?: e::class.java.simpleName}"
          }

          // Preserve incoming files as recovery evidence whenever this entry could not be rolled back.
          if (entryRollbackSucceeded) {
            try {
              entry.incoming?.let { inc ->
                if (inc.exists() && !inc.deleteRecursively()) {
                  throw IOException("Could not delete staged incoming copy: ${inc.name}")
                }
              }
            } catch (e: Exception) {
              incomingCleanupSucceeded = false
              failures += e.message ?: entry.incoming?.name.orEmpty()
            }
          }

          if (entryRollbackSucceeded && incomingCleanupSucceeded) {
            updatedEntries[index] = entry.copy(rolledBack = true)
            try {
              write(record.copy(entries = updatedEntries.toList()))
            } catch (e: Exception) {
              failures += "Could not checkpoint rollback for ${entry.target.name}: ${e.message ?: e::class.java.simpleName}"
            }
          }
        }

        if (failures.isNotEmpty()) {
          // Keep journal, incoming files and remaining .restore-bak files intact for recovery!
          RecoveryResult.RecoveryRequired("Startup restore recovery incomplete: ${failures.joinToString("; ")}")
        } else if (!clear()) {
          RecoveryResult.RecoveryRequired("Could not remove rolled-back restore journal.")
        } else {
          RecoveryResult.RecoveredRolledBack
        }
      }
    }
  }

  companion object {
    private const val KEY_SCHEMA = "schema_version"
    private const val KEY_PHASE = "phase"
    private const val KEY_COUNT = "count"
    private const val MAX_ENTRIES = 16
  }
}
