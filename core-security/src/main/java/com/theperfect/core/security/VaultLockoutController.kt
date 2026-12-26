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
    val path = stateFile.toPath()
    if (!stateFile.exists() && !java.nio.file.Files.isSymbolicLink(path)) return PersistedLockoutRecord()
    val props = Properties()
    try {
      if (!java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        return corruptedFailClosedRecord()
      }
      val bytes = java.nio.file.Files.newInputStream(path, java.nio.file.LinkOption.NOFOLLOW_LINKS).use { input ->
        val buffer = ByteArray(MAX_STATE_BYTES + 1)
        var total = 0
        while (total < buffer.size) {
          val read = input.read(buffer, total, buffer.size - total)
          if (read == -1) break
          total += read
        }
        if (total > MAX_STATE_BYTES) {
          return corruptedFailClosedRecord()
        }
        buffer.copyOf(total)
      }
      bytes.inputStream().use { props.load(it) }
    } catch (_: Exception) {
      return corruptedFailClosedRecord()
    }
    val rawFailed = props.getProperty(KEY_FAILED_ATTEMPTS)
    val failed = if (rawFailed == null) {
      0
    } else {
      rawFailed.toIntOrNull()?.coerceAtLeast(0) ?: return corruptedFailClosedRecord()
    }
    val hasNewKeys = props.containsKey(KEY_LOCK_START_ELAPSED) || props.containsKey(KEY_LOCK_DURATION)
    if (hasNewKeys) {
      val rawDuration = props.getProperty(KEY_LOCK_DURATION)
      val lockDuration = if (rawDuration == null) {
        0L
      } else {
        rawDuration.toLongOrNull()?.coerceIn(0L, PersistedVaultLockoutController.MAX_COOLDOWN_MS)
          ?: return corruptedFailClosedRecord()
      }
      val rawStart = props.getProperty(KEY_LOCK_START_ELAPSED)
      val lockStart = if (rawStart == null) {
        null
      } else {
        rawStart.toLongOrNull() ?: return corruptedFailClosedRecord()
      }
      return PersistedLockoutRecord(
        failedAttempts = failed,
        lockStartElapsedMs = lockStart?.takeIf { it >= 0L },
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

  private fun corruptedFailClosedRecord(): PersistedLockoutRecord = PersistedLockoutRecord(
    failedAttempts = PersistedVaultLockoutController.FREE_ATTEMPTS_BEFORE_COOLDOWN + 1,
    lockStartElapsedMs = null,
    lockDurationMs = PersistedVaultLockoutController.MAX_COOLDOWN_MS,
  )

  @Synchronized
  override fun write(record: PersistedLockoutRecord) {
    val durationMs = record.lockDurationMs.coerceIn(0L, PersistedVaultLockoutController.MAX_COOLDOWN_MS)
    val props = Properties().apply {
      setProperty(KEY_FAILED_ATTEMPTS, record.failedAttempts.coerceAtLeast(0).toString())
      setProperty(KEY_LOCK_DURATION, durationMs.toString())
      if (record.lockStartElapsedMs != null && durationMs > 0L) {
        setProperty(KEY_LOCK_START_ELAPSED, record.lockStartElapsedMs.toString())
      }
    }
    writeSyncedAtomically(stateFile) { props.store(it, "vault-lockout-v2") }
  }

  companion object {
    private const val MAX_STATE_BYTES = 4 * 1024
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
    val durationMs = record.lockDurationMs.coerceIn(0L, MAX_COOLDOWN_MS)
    if (durationMs <= 0L) {
      return VaultLockoutStatus(
        failedAttempts = record.failedAttempts,
        lockedUntilEpochMs = null,
        remainingLockoutMs = 0L,
        autoWipeEnabled = false,
      )
    }

    val remaining = if (startElapsed == null || startElapsed < 0L || nowElapsedMs < startElapsed) {
      // Reboot detected or missing/corrupt start timestamp while duration > 0:
      // conservatively apply bounded lockDurationMs starting from nowElapsedMs.
      store.write(
        PersistedLockoutRecord(
          failedAttempts = record.failedAttempts,
          lockStartElapsedMs = nowElapsedMs,
          lockDurationMs = durationMs,
        ),
      )
      durationMs
    } else {
      (durationMs - (nowElapsedMs - startElapsed)).coerceIn(0L, MAX_COOLDOWN_MS)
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
    val nextAttempts = if (current.failedAttempts >= Int.MAX_VALUE) Int.MAX_VALUE else current.failedAttempts.coerceAtLeast(0) + 1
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
    val remainingMs = (legacyLockedUntil - legacyMigrationWallClock()).coerceIn(0L, MAX_COOLDOWN_MS)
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
