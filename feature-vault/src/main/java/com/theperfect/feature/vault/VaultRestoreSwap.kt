package com.theperfect.feature.vault

import java.io.File
import java.io.IOException

class VaultRestoreException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * Thrown when rollback itself fails or is incomplete. Callers MUST preserve backup and journal files
 * and MUST NOT tell the user that the old vault was safely restored.
 */
class VaultRollbackFailedException(
  message: String,
  val failures: List<Throwable>,
) : IllegalStateException(message, failures.firstOrNull()) {
  init {
    failures.drop(1).forEach { addSuppressed(it) }
  }
}

/**
 * Live vault फ़ाइलों को नई फ़ाइलों से बदलता है। हर बदलाव से पहले पुराने को `.restore-bak` नाम दिया जाता है।
 * कोई भी कदम विफल हो तो हर फ़ाइल को पुरानी हालत में लौटाने की best-effort कोशिश होती है।
 * अगर rollback भी विफल हो तो [VaultRollbackFailedException] फेंका जाता है और backup फ़ाइलें सुरक्षित रखी जाती हैं।
 */
internal class VaultRestoreSwap(
  private val moveFn: (File, File) -> Unit = ::move,
) {
  /** [target] को [incoming] से बदलो। [incoming] null हो तो सिर्फ़ [target] हटेगा (जैसे WAL sidecar)। */
  data class Replacement(val target: File, val incoming: File?)

  class Outcome internal constructor(
    private val placed: List<File>,
    private val backups: Map<File, File>,
    private val moveFn: (File, File) -> Unit,
  ) {
    /** नया vault सही पाए जाने के बाद पुराने बैकअप मिटाता है। इसके बाद वापसी नहीं होती। */
    fun discardOldCopies() {
      backups.values.forEach { it.deleteRecursively() }
    }

    /** Swap को पलटकर पुरानी फ़ाइलें वापस लगाता है। विफल होने पर [VaultRollbackFailedException] फेंकता है। */
    fun revert() {
      undo(placed, backups, moveFn)
    }
  }

  fun swap(replacements: List<Replacement>): Outcome {
    replacements.forEach { r ->
      r.incoming?.let { require(it.exists()) { "Incoming file missing: ${it.name}" } }
    }
    val backups = LinkedHashMap<File, File>()
    val placed = mutableListOf<File>()
    try {
      for (r in replacements) {
        if (r.target.exists()) {
          val bak = File(r.target.path + BAK_SUFFIX)
          check(!bak.exists()) { "Old backup already present: ${bak.name}" }
          moveFn(r.target, bak)
          backups[r.target] = bak
        }
      }
      for (r in replacements) {
        val src = r.incoming ?: continue
        moveFn(src, r.target)
        placed += r.target
      }
      return Outcome(placed.toList(), backups.toMap(), moveFn)
    } catch (e: Exception) {
      try {
        undo(placed, backups, moveFn)
      } catch (rollbackErr: VaultRollbackFailedException) {
        rollbackErr.addSuppressed(e)
        throw rollbackErr
      }
      throw VaultRestoreException("Restore विफल हुआ। पुराना vault वापस लगा दिया गया है।", e)
    }
  }

  companion object {
    const val BAK_SUFFIX = ".restore-bak"

    internal fun undo(
      placed: List<File>,
      backups: Map<File, File>,
      moveFn: (File, File) -> Unit = ::move,
    ) {
      val failures = mutableListOf<Throwable>()
      for (file in placed.asReversed()) {
        try {
          if (file.exists() && !file.deleteRecursively()) {
            failures += IOException("Failed to remove placed file: ${file.name}")
          }
        } catch (t: Throwable) {
          failures += t
        }
      }
      for ((target, bak) in backups.entries.toList().asReversed()) {
        try {
          if (!bak.exists()) {
            if (!target.exists()) {
              failures += IOException("Backup missing during rollback: ${bak.name}")
            }
            continue
          }
          if (target.exists() && !target.deleteRecursively()) {
            failures += IOException("Failed to clear target before restore: ${target.name}")
            continue
          }
          moveFn(bak, target)
        } catch (t: Throwable) {
          failures += t
        }
      }
      if (failures.isNotEmpty()) {
        throw VaultRollbackFailedException(
          "Rollback incomplete for ${failures.size} step(s). Backup files were preserved.",
          failures,
        )
      }
    }

    internal fun move(src: File, dst: File) {
      if (!src.renameTo(dst)) throw IOException("Move failed: ${src.name} -> ${dst.name}")
    }
  }
}
