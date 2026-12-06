package com.theperfect.core.security

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    // Clock rollback defense: moving clock backward must NOT shorten or clear lockout.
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
}
