package com.theperfect.core.security

import java.io.File
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersistedVaultLockoutControllerTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun lockoutController_escalatesExponentiallyPersistsAcrossRestartAndResistsClockRollback() {
    val stateFile = File(tempFolder.newFolder("lockout"), "lockout_state.properties")
    val controller = PersistedVaultLockoutController(FileLockoutStateStore(stateFile))

    var now = 1_000_000L
    // Attempts 1..4 do not trigger cooldown yet.
    for (attempt in 1..4) {
      val status = controller.recordFailedAttempt(now)
      assertEquals(attempt, status.failedAttempts)
      assertFalse("Attempt $attempt must not lock out yet", status.isLockedOut)
      assertFalse("Auto-wipe must stay disabled by default", status.autoWipeEnabled)
      now += 1_000L
    }

    // Attempt 5 triggers 30s lockout.
    val fifth = controller.recordFailedAttempt(now)
    assertEquals(5, fifth.failedAttempts)
    assertTrue(fifth.isLockedOut)
    assertEquals(30_000L, fifth.remainingLockoutMs)
    assertFalse(fifth.autoWipeEnabled)

    // Simulate process kill & restart by instantiating a brand-new controller from the same file.
    val restartedController = PersistedVaultLockoutController(FileLockoutStateStore(stateFile))
    val afterRestart = restartedController.currentStatus(now + 10_000L)
    assertEquals(5, afterRestart.failedAttempts)
    assertTrue("Lockout must survive app restart", afterRestart.isLockedOut)
    assertEquals(20_000L, afterRestart.remainingLockoutMs)

    // Clock rollback / reboot defense: monotonic clock moving backward must NOT shorten or clear lockout.
    val afterRollback = restartedController.currentStatus(now - 500_000L)
    assertTrue("Backward clock manipulation must not bypass lockout", afterRollback.isLockedOut)
    assertEquals(30_000L, afterRollback.remainingLockoutMs)

    // After 30s elapse, cooldown expires, then attempt 6 escalates to 60s.
    now += 30_000L
    assertFalse(restartedController.currentStatus(now).isLockedOut)
    val sixth = restartedController.recordFailedAttempt(now)
    assertEquals(60_000L, sixth.remainingLockoutMs)

    // Escalate to cap (30 min = 1,800,000 ms) and confirm auto-wipe stays disabled even at 15 failures.
    var latest = sixth
    repeat(9) {
      now += latest.remainingLockoutMs
      latest = restartedController.recordFailedAttempt(now)
    }
    assertEquals(15, latest.failedAttempts)
    assertEquals(PersistedVaultLockoutController.MAX_COOLDOWN_MS, latest.remainingLockoutMs)
    assertFalse("Auto-wipe must remain disabled even after repeated lockouts", latest.autoWipeEnabled)

    // Successful unlock resets failed attempt count and clears persisted lockout.
    restartedController.recordSuccessfulUnlock()
    val reset = PersistedVaultLockoutController(FileLockoutStateStore(stateFile)).currentStatus(now)
    assertEquals(0, reset.failedAttempts)
    assertFalse(reset.isLockedOut)
  }

  @Test
  fun forwardWallClockJump_doesNotEndLockout_untilMonotonicClockPassesDuration() {
    val stateFile = File(tempFolder.newFolder("lockout_wall_jump"), "lockout_state.properties")
    var monotonicNow = 10_000L
    var wallNow = 1_700_000_000_000L
    val controller = PersistedVaultLockoutController(
      store = FileLockoutStateStore(stateFile),
      monotonicClock = { monotonicNow },
      legacyMigrationWallClock = { wallNow },
    )

    repeat(5) { controller.recordFailedAttempt() }
    val initial = controller.currentStatus()
    assertTrue(initial.isLockedOut)
    assertEquals(30_000L, initial.remainingLockoutMs)

    // Jump wall clock forward by 1 day, while monotonic clock advances by only 5 seconds.
    wallNow += 24L * 60L * 60L * 1000L
    monotonicNow += 5_000L

    val afterWallJump = controller.currentStatus()
    assertTrue("Forward wall-clock jump must not end lockout", afterWallJump.isLockedOut)
    assertEquals(25_000L, afterWallJump.remainingLockoutMs)

    // Lockout ends once monotonic clock passes the full 30s duration.
    monotonicNow += 25_000L
    val expired = controller.currentStatus()
    assertFalse("Lockout must end when monotonic clock reaches duration", expired.isLockedOut)
    assertEquals(0L, expired.remainingLockoutMs)
  }

  @Test
  fun rebootDetected_whenMonotonicClockResetsToSmallValue_reappliesFullDuration() {
    val stateFile = File(tempFolder.newFolder("lockout_reboot"), "lockout_state.properties")
    var monotonicNow = 1_000_000L
    val controllerBeforeReboot = PersistedVaultLockoutController(
      store = FileLockoutStateStore(stateFile),
      monotonicClock = { monotonicNow },
    )

    repeat(5) { controllerBeforeReboot.recordFailedAttempt() }
    monotonicNow += 10_000L
    assertEquals(20_000L, controllerBeforeReboot.currentStatus().remainingLockoutMs)

    // Simulate device reboot: monotonic clock resets to a small value (< lockStartElapsedMs).
    monotonicNow = 2_000L
    val controllerAfterReboot = PersistedVaultLockoutController(
      store = FileLockoutStateStore(stateFile),
      monotonicClock = { monotonicNow },
    )
    val statusAtReboot = controllerAfterReboot.currentStatus()
    assertTrue("Reboot must conservatively re-apply full lockout duration", statusAtReboot.isLockedOut)
    assertEquals(30_000L, statusAtReboot.remainingLockoutMs)

    // 10s after reboot: 20s remaining.
    monotonicNow += 10_000L
    assertEquals(20_000L, controllerAfterReboot.currentStatus().remainingLockoutMs)

    // Full 30s after reboot: lockout expires cleanly.
    monotonicNow += 20_000L
    val expiredAfterReboot = controllerAfterReboot.currentStatus()
    assertFalse(expiredAfterReboot.isLockedOut)
    assertEquals(0L, expiredAfterReboot.remainingLockoutMs)
  }

  @Test
  fun migrationFromLegacyLockedUntilEpochMs_convertsToMonotonicKeysAndResistsWallClockJumps() {
    val stateFile = File(tempFolder.newFolder("lockout_migration"), "lockout_state.properties")
    val legacyWallNow = 1_700_000_010_000L
    val legacyLockedUntil = 1_700_000_030_000L // 20s remaining at migration time
    stateFile.writeText(
      """
      failed_attempts=5
      locked_until_epoch_ms=$legacyLockedUntil
      last_failure_epoch_ms=1700000000000
      """.trimIndent(),
    )

    var monotonicNow = 50_000L
    var wallNow = legacyWallNow
    val controller = PersistedVaultLockoutController(
      store = FileLockoutStateStore(stateFile),
      monotonicClock = { monotonicNow },
      legacyMigrationWallClock = { wallNow },
    )

    val migratedStatus = controller.currentStatus()
    assertEquals(5, migratedStatus.failedAttempts)
    assertTrue(migratedStatus.isLockedOut)
    assertEquals(20_000L, migratedStatus.remainingLockoutMs)

    // Verify file on disk now holds new monotonic keys and no legacy locked_until_epoch_ms key.
    val storedProps = Properties().apply { stateFile.inputStream().use { load(it) } }
    assertEquals("5", storedProps.getProperty("failed_attempts"))
    assertEquals("50000", storedProps.getProperty("lock_start_elapsed_ms"))
    assertEquals("20000", storedProps.getProperty("lock_duration_ms"))
    assertNull(storedProps.getProperty("locked_until_epoch_ms"))

    // Subsequent wall-clock jump +1 day must not bypass migrated monotonic lockout.
    wallNow += 24L * 60L * 60L * 1000L
    monotonicNow += 10_000L
    val afterJump = controller.currentStatus()
    assertTrue(afterJump.isLockedOut)
    assertEquals(10_000L, afterJump.remainingLockoutMs)

    monotonicNow += 10_000L
    assertFalse(controller.currentStatus().isLockedOut)
  }

  @Test
  fun migrationFromExpiredLegacyLockedUntilEpochMs_clearsLockoutAndWritesNewKeys() {
    val stateFile = File(tempFolder.newFolder("lockout_migration_expired"), "lockout_state.properties")
    stateFile.writeText(
      """
      failed_attempts=5
      locked_until_epoch_ms=1700000000000
      last_failure_epoch_ms=1699999970000
      """.trimIndent(),
    )

    val controller = PersistedVaultLockoutController(
      store = FileLockoutStateStore(stateFile),
      monotonicClock = { 5_000L },
      legacyMigrationWallClock = { 1_700_000_060_000L },
    )

    val status = controller.currentStatus()
    assertEquals(5, status.failedAttempts)
    assertFalse(status.isLockedOut)
    assertEquals(0L, status.remainingLockoutMs)

    val storedProps = Properties().apply { stateFile.inputStream().use { load(it) } }
    assertEquals("5", storedProps.getProperty("failed_attempts"))
    assertEquals("0", storedProps.getProperty("lock_duration_ms"))
    assertNull(storedProps.getProperty("locked_until_epoch_ms"))
  }

  @Test
  fun corruptedStateFile_failsClosedWithMaxCooldown() {
    val stateFile = File(tempFolder.newFolder("lockout_corrupt"), "lockout_state.properties")
    stateFile.writeText("failed_attempts=not-a-number\nlock_duration_ms=abc\n")
    val controller = PersistedVaultLockoutController(
      store = FileLockoutStateStore(stateFile),
      monotonicClock = { 10_000L },
    )
    val status = controller.currentStatus()
    assertTrue(status.isLockedOut)
    assertEquals(PersistedVaultLockoutController.MAX_COOLDOWN_MS, status.remainingLockoutMs)
  }

  @Test
  fun intMaxFailedAttempts_saturatesWithoutResettingCooldown() {
    val stateFile = File(tempFolder.newFolder("lockout_overflow"), "lockout_state.properties")
    stateFile.writeText("failed_attempts=${Int.MAX_VALUE}\nlock_duration_ms=0\n")
    val controller = PersistedVaultLockoutController(
      store = FileLockoutStateStore(stateFile),
      monotonicClock = { 10_000L },
    )
    val status = controller.recordFailedAttempt(10_000L)
    assertEquals(Int.MAX_VALUE, status.failedAttempts)
    assertTrue(status.isLockedOut)
    assertEquals(PersistedVaultLockoutController.MAX_COOLDOWN_MS, status.remainingLockoutMs)
  }

  @Test
  fun oversizedDurationAndMissingStart_clampsAndFailsClosed() {
    val stateFile = File(tempFolder.newFolder("lockout_clamp"), "lockout_state.properties")
    stateFile.writeText("failed_attempts=5\nlock_duration_ms=999999999999\n")
    val controller = PersistedVaultLockoutController(
      store = FileLockoutStateStore(stateFile),
      monotonicClock = { 20_000L },
    )
    val status = controller.currentStatus()
    assertTrue(status.isLockedOut)
    assertEquals(PersistedVaultLockoutController.MAX_COOLDOWN_MS, status.remainingLockoutMs)
  }
}
