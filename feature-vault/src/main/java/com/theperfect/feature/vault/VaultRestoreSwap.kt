package com.theperfect.feature.vault

import java.io.File
import java.io.IOException

class VaultRestoreException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * Live vault फ़ाइलों को नई फ़ाइलों से बदलता है। हर बदलाव से पहले पुराने को `.restore-bak` नाम दिया जाता है।
 * कोई भी कदम विफल हो तो सब कुछ पुरानी हालत में लौटाया जाता है। पुराने बैकअप तब तक नहीं मिटते
 * जब तक [Outcome.discardOldCopies] न बुलाया जाए।
 */
internal class VaultRestoreSwap {
  /** [target] को [incoming] से बदलो। [incoming] null हो तो सिर्फ़ [target] हटेगा (जैसे WAL sidecar)। */
  data class Replacement(val target: File, val incoming: File?)

  class Outcome internal constructor(
    private val placed: List<File>,
    private val backups: Map<File, File>,
  ) {
    /** नया vault सही पाए जाने के बाद पुराने बैकअप मिटाता है। इसके बाद वापसी नहीं होती। */
    fun discardOldCopies() {
      backups.values.forEach { it.deleteRecursively() }
    }

    /** Swap को पलटकर पुरानी फ़ाइलें वापस लगाता है। */
    fun revert() {
      undo(placed, backups)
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
          move(r.target, bak)
          backups[r.target] = bak
        }
      }
      for (r in replacements) {
        val src = r.incoming ?: continue
        move(src, r.target)
        placed += r.target
      }
      return Outcome(placed.toList(), backups.toMap())
    } catch (e: Exception) {
      undo(placed, backups)
      throw VaultRestoreException("Restore विफल हुआ। पुराना vault वापस लगा दिया गया है।", e)
    }
  }

  companion object {
    const val BAK_SUFFIX = ".restore-bak"

    internal fun undo(placed: List<File>, backups: Map<File, File>) {
      placed.forEach { it.deleteRecursively() }
      backups.forEach { (target, bak) -> move(bak, target) }
    }

    internal fun move(src: File, dst: File) {
      if (!src.renameTo(dst)) throw IOException("Move failed: ${src.name} -> ${dst.name}")
    }
  }
}
