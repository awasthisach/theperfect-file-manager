package com.theperfect.core.security

import com.theperfect.core.model.security.VaultLockoutStatus
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

data class PersistedLockoutRecord(
  val failedAttempts: Int = 0,
  val lockedUntilEpochMs: Long? = null,
  val lastFailureEpochMs: Long? = null,
)

interface LockoutStateStore {
  fun read(): PersistedLockoutRecord

  fun write(record: PersistedLockoutRecord)
}

/**
 * Atomic file-backed lockout state store so killing or restarting the app cannot reset failed attempts.
 */
class FileLockoutStateStore(
  private val stateFile: File,
) : LockoutStateStore {

  @Synchronized
  override fun read(): PersistedLockoutRecord {
    if (!stateFile.exists()) return PersistedLockoutRecord()
    val props = Properties()
    stateFile.inputStream().use { props.load(it) }
    val failed = props.getProperty(KEY_FAILED_ATTEMPTS)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
    val lockedUntil = props.getProperty(KEY_LOCKED_UNTIL)?.toLongOrNull()
    val lastFailure = props.getProperty(KEY_LAST_FAILURE)?.toLongOrNull()
    return PersistedLockoutRecord(
      failedAttempts = failed,
      lockedUntilEpochMs = lockedUntil,
      lastFailureEpochMs = lastFailure,
    )
  }

  @Synchronized
  override fun write(record: PersistedLockoutRecord) {
    val parent = stateFile.parentFile ?: error("Lockout state file must have a parent directory.")
    parent.mkdirs()
    val props = Properties().apply {
      setProperty(KEY_FAILED_ATTEMPTS, record.failedAttempts.toString())
      if (record.lockedUntilEpochMs != null) {
        setProperty(KEY_LOCKED_UNTIL, record.lockedUntilEpochMs.toString())
      }
      if (record.lastFailureEpochMs != null) {
        setProperty(KEY_LAST_FAILURE, record.lastFailureEpochMs.toString())
      }
    }
    val tmp = File(parent, ".${stateFile.name}.tmp")
    tmp.outputStream().use { props.store(it, "vault-lockout-v1") }
    Files.move(
      tmp.toPath(),
      stateFile.toPath(),
      StandardCopyOption.REPLACE_EXISTING,
      StandardCopyOption.ATOMIC_MOVE,
    )
  }

  companion object {
    private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
    private const val KEY_LOCKED_UNTIL = "locked_until_epoch_ms"
    private const val KEY_LAST_FAILURE = "last_failure_epoch_ms"
  }
}

/**
 * Persisted exponential backoff lockout controller (docs/VAULT_RECOVERY_POLICY.md):
 * - Cooldown begins at 5 consecutive failures and escalates up to a 30-minute bounded cap.
 * - Survives app restart via [LockoutStateStore].
 * - Resists backward clock rollback (uses effectiveNow >= lastFailureEpochMs).
 * - Auto-wipe on failed attempts is DISABLED (`autoWipeEnabled = false`).
 */
class PersistedVaultLockoutController(
  private val store: LockoutStateStore,
) {

  @Synchronized
  fun currentStatus(nowEpochMs: Long): VaultLockoutStatus {
    val record = store.read()
    val lockedUntil = record.lockedUntilEpochMs
    val effectiveNow = if (record.lastFailureEpochMs != null && nowEpochMs < record.lastFailureEpochMs) {
      // Clock rolled backwards: do not shorten an active lockout window.
      record.lastFailureEpochMs
    } else {
      nowEpochMs
    }
    val remaining = if (lockedUntil != null && lockedUntil > effectiveNow) {
      lockedUntil - effectiveNow
    } else {
      0L
    }
    return VaultLockoutStatus(
      failedAttempts = record.failedAttempts,
      lockedUntilEpochMs = if (remaining > 0L) lockedUntil else null,
      remainingLockoutMs = remaining,
      autoWipeEnabled = false,
    )
  }

  @Synchronized
  fun recordFailedAttempt(nowEpochMs: Long): VaultLockoutStatus {
    val current = store.read()
    val effectiveNow = if (current.lastFailureEpochMs != null && nowEpochMs < current.lastFailureEpochMs) {
      current.lastFailureEpochMs
    } else {
      nowEpochMs
    }
    val nextAttempts = current.failedAttempts + 1
    val cooldownMs = computeCooldownMs(nextAttempts)
    val lockedUntil = if (cooldownMs > 0L) effectiveNow + cooldownMs else null
    val updated = PersistedLockoutRecord(
      failedAttempts = nextAttempts,
      lockedUntilEpochMs = lockedUntil,
      lastFailureEpochMs = effectiveNow,
    )
    store.write(updated)
    return VaultLockoutStatus(
      failedAttempts = nextAttempts,
      lockedUntilEpochMs = lockedUntil,
      remainingLockoutMs = cooldownMs,
      autoWipeEnabled = false,
    )
  }

  @Synchronized
  fun recordSuccessfulUnlock() {
    store.write(PersistedLockoutRecord(failedAttempts = 0, lockedUntilEpochMs = null, lastFailureEpochMs = null))
  }

  companion object {
    const val FREE_ATTEMPTS_BEFORE_COOLDOWN: Int = 4
    const val MAX_COOLDOWN_MS: Long = 30L * 60L * 1000L // 30 minutes cap

    fun computeCooldownMs(consecutiveFailures: Int): Long = when {
      consecutiveFailures <= FREE_ATTEMPTS_BEFORE_COOLDOWN -> 0L
      consecutiveFailures == 5 -> 30_000L
      consecutiveFailures == 6 -> 60_000L
      consecutiveFailures == 7 -> 120_000L
      consecutiveFailures == 8 -> 300_000L
      consecutiveFailures == 9 -> 900_000L
      else -> MAX_COOLDOWN_MS
    }
  }
}
