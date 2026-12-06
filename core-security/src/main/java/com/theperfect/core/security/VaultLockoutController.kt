package com.theperfect.core.security

import android.os.SystemClock
import com.theperfect.core.model.security.VaultLockoutStatus
import java.io.File
import java.util.Properties

data class PersistedLockoutRecord(
  val failedAttempts: Int = 0,
  val lockStartElapsedMs: Long? = null,
  val lockDurationMs: Long = 0L,
  val legacyLockedUntilEpochMs: Long? = null,
)

interface LockoutStateStore {
  fun read(): PersistedLockoutRecord

  fun write(record: PersistedLockoutRecord)
}

/**
 * Atomic file-backed lockout state store so killing or restarting the app cannot reset failed attempts.
 * Persists monotonic lockout fields (`lock_start_elapsed_ms`, `lock_duration_ms`) and supports
 * one-time read migration from legacy wall-clock `locked_until_epoch_ms` files.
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
    val hasNewKeys = props.containsKey(KEY_LOCK_START_ELAPSED) || props.containsKey(KEY_LOCK_DURATION)
    if (hasNewKeys) {
      val lockStart = props.getProperty(KEY_LOCK_START_ELAPSED)?.toLongOrNull()
      val lockDuration = props.getProperty(KEY_LOCK_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
      return PersistedLockoutRecord(
        failedAttempts = failed,
        lockStartElapsedMs = lockStart,
        lockDurationMs = lockDuration,
        legacyLockedUntilEpochMs = null,
      )
    }
    val legacyLockedUntil = props.getProperty(KEY_LEGACY_LOCKED_UNTIL)?.toLongOrNull()
    return PersistedLockoutRecord(
      failedAttempts = failed,
      lockStartElapsedMs = null,
      lockDurationMs = 0L,
      legacyLockedUntilEpochMs = legacyLockedUntil,
    )
  }

  @Synchronized
  override fun write(record: PersistedLockoutRecord) {
    val parent = stateFile.parentFile ?: error("Lockout state file must have a parent directory.")
    parent.mkdirs()
    val durationMs = record.lockDurationMs.coerceAtLeast(0L)
    val props = Properties().apply {
      setProperty(KEY_FAILED_ATTEMPTS, record.failedAttempts.toString())
      setProperty(KEY_LOCK_DURATION, durationMs.toString())
      if (record.lockStartElapsedMs != null && durationMs > 0L) {
        setProperty(KEY_LOCK_START_ELAPSED, record.lockStartElapsedMs.toString())
      }
    }
    val tmp = File(parent, ".${stateFile.name}.tmp")
    try {
      tmp.outputStream().use { props.store(it, "vault-lockout-v2") }
      moveFileAtomicallyWithFallback(tmp, stateFile)
    } catch (e: Exception) {
      tmp.delete()
      throw e
    }
  }

  companion object {
    private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
    private const val KEY_LOCK_START_ELAPSED = "lock_start_elapsed_ms"
    private const val KEY_LOCK_DURATION = "lock_duration_ms"
    private const val KEY_LEGACY_LOCKED_UNTIL = "locked_until_epoch_ms"
  }
}

/**
 * Persisted exponential backoff lockout controller (docs/VAULT_RECOVERY_POLICY.md):
 * - Uses monotonic elapsed-realtime clock ([monotonicClock]) so wall-clock jumps never bypass lockouts.
 * - Cooldown begins at 5 consecutive failures and escalates up to a 30-minute bounded cap.
 * - Survives app restart via [LockoutStateStore].
 * - Reboot detection: if `now < lockStartElapsedMs`, conservatively re-applies the full
 *   `lockDurationMs` from `now`.
 * - Auto-wipe on failed attempts is DISABLED (`autoWipeEnabled = false`).
 */
class PersistedVaultLockoutController(
  private val store: LockoutStateStore,
  private val monotonicClock: () -> Long = { SystemClock.elapsedRealtime() },
  private val legacyMigrationWallClock: () -> Long = { System.currentTimeMillis() },
) {

  internal fun nowElapsedMs(): Long = monotonicClock()

  @Synchronized
  fun currentStatus(nowElapsedMs: Long = monotonicClock()): VaultLockoutStatus {
    val record = readAndMigrateIfNeeded(nowElapsedMs)
    val startElapsed = record.lockStartElapsedMs
    val durationMs = record.lockDurationMs.coerceAtLeast(0L)
    if (startElapsed == null || durationMs <= 0L) {
      return VaultLockoutStatus(
        failedAttempts = record.failedAttempts,
        lockedUntilEpochMs = null,
        remainingLockoutMs = 0L,
        autoWipeEnabled = false,
      )
    }

    val remaining = if (nowElapsedMs < startElapsed) {
      // Reboot detected (monotonic clock reset below lockStartElapsedMs):
      // conservatively apply full lockDurationMs starting from nowElapsedMs.
      store.write(
        PersistedLockoutRecord(
          failedAttempts = record.failedAttempts,
          lockStartElapsedMs = nowElapsedMs,
          lockDurationMs = durationMs,
        ),
      )
      durationMs
    } else {
      (durationMs - (nowElapsedMs - startElapsed)).coerceAtLeast(0L)
    }

    return VaultLockoutStatus(
      failedAttempts = record.failedAttempts,
      lockedUntilEpochMs = null,
      remainingLockoutMs = remaining,
      autoWipeEnabled = false,
    )
  }

  @Synchronized
  fun recordFailedAttempt(nowElapsedMs: Long = monotonicClock()): VaultLockoutStatus {
    val current = readAndMigrateIfNeeded(nowElapsedMs)
    val nextAttempts = current.failedAttempts + 1
    val cooldownMs = computeCooldownMs(nextAttempts)
    val updated = PersistedLockoutRecord(
      failedAttempts = nextAttempts,
      lockStartElapsedMs = if (cooldownMs > 0L) nowElapsedMs else null,
      lockDurationMs = cooldownMs,
    )
    store.write(updated)
    return VaultLockoutStatus(
      failedAttempts = nextAttempts,
      lockedUntilEpochMs = null,
      remainingLockoutMs = cooldownMs,
      autoWipeEnabled = false,
    )
  }

  @Synchronized
  fun recordSuccessfulUnlock() {
    store.write(
      PersistedLockoutRecord(
        failedAttempts = 0,
        lockStartElapsedMs = null,
        lockDurationMs = 0L,
      ),
    )
  }

  private fun readAndMigrateIfNeeded(nowElapsedMs: Long): PersistedLockoutRecord {
    val record = store.read()
    val legacyLockedUntil = record.legacyLockedUntilEpochMs ?: return record
    val remainingMs = (legacyLockedUntil - legacyMigrationWallClock()).coerceAtLeast(0L)
    val migrated = if (remainingMs > 0L) {
      PersistedLockoutRecord(
        failedAttempts = record.failedAttempts,
        lockStartElapsedMs = nowElapsedMs,
        lockDurationMs = remainingMs,
      )
    } else {
      PersistedLockoutRecord(
        failedAttempts = record.failedAttempts,
        lockStartElapsedMs = null,
        lockDurationMs = 0L,
      )
    }
    store.write(migrated)
    return migrated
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
