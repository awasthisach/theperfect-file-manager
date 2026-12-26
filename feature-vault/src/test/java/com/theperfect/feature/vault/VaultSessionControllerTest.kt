package com.theperfect.feature.vault

import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.model.security.VaultAuthMethod
import com.theperfect.core.model.security.VaultLockedException
import com.theperfect.core.model.security.VaultRecoveryReason
import com.theperfect.core.model.security.VaultState
import com.theperfect.core.model.security.VaultUnlockOutcome
import com.theperfect.core.security.AndroidKeystoreKekProvider
import com.theperfect.core.security.FileLockoutStateStore
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.KeystoreKekProvider
import com.theperfect.core.security.KeystoreKeyInvalidatedException
import com.theperfect.core.security.KeystoreWrappedDek
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultCryptoConstants
import com.theperfect.core.security.VaultKeyManager
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultSessionControllerTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class FakeSession(
    val openedKeyMaterial: DatabaseKeyMaterial,
  ) : Closeable {
    var closed: Boolean = false
      private set

    override fun close() {
      closed = true
    }
  }

  private class InMemoryFakeKeystore : KeystoreKekProvider {
    override val keyAlias: String = AndroidKeystoreKekProvider.DEFAULT_KEY_ALIAS
    override val requiresUserAuthentication: Boolean = true
    private var key: SecretKey? = null
    var invalidated: Boolean = false

    override fun hasKey(): Boolean = key != null
    override fun generateAuthBoundKey() {
      key = KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()
      invalidated = false
    }
    override fun deleteKey() {
      key = null
    }
    override fun createEncryptCipher(): Cipher {
      if (invalidated) throw KeystoreKeyInvalidatedException()
      val iv = ByteArray(VaultCryptoConstants.GCM_IV_BYTES).also { SecureRandom().nextBytes(it) }
      return Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION).apply {
        init(Cipher.ENCRYPT_MODE, requireNotNull(key), GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv))
      }
    }
    override fun createDecryptCipher(iv: ByteArray): Cipher {
      if (invalidated) throw KeystoreKeyInvalidatedException()
      return Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION).apply {
        init(Cipher.DECRYPT_MODE, requireNotNull(key), GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv))
      }
    }
    override fun wrapDek(authenticatedCipher: Cipher, dekBytes: ByteArray): KeystoreWrappedDek {
      authenticatedCipher.updateAAD(AndroidKeystoreKekProvider.KEYSTORE_WRAP_AAD)
      return KeystoreWrappedDek(keyAlias, authenticatedCipher.iv.copyOf(), authenticatedCipher.doFinal(dekBytes))
    }
    override fun unwrapDek(authenticatedCipher: Cipher, wrapped: KeystoreWrappedDek): ByteArray {
      if (invalidated) throw KeystoreKeyInvalidatedException()
      authenticatedCipher.updateAAD(AndroidKeystoreKekProvider.KEYSTORE_WRAP_AAD)
      return authenticatedCipher.doFinal(wrapped.ciphertextWithTag)
    }
  }

  @Test
  fun lifecycle_locksExplicitlyAndOnIdleTimeoutWipingKeyMaterialAndBlockingDomainAccess() {
    val dir = tempFolder.newFolder("vault_lifecycle")
    val keystore = InMemoryFakeKeystore()
    val keyManager = VaultKeyManager(
      keystoreKekProvider = keystore,
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
      lockoutController = PersistedVaultLockoutController(FileLockoutStateStore(File(dir, "lockout.properties"))),
    )
    var now = 100_000L
    val openedSessions = mutableListOf<FakeSession>()
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { keyMaterial -> FakeSession(keyMaterial).also { openedSessions.add(it) } },
      idleTimeoutMs = 60_000L,
      monotonicClock = { now },
    )

    assertEquals(VaultState.Uninitialized, controller.state.value)
    assertEquals(0L, controller.sessionGeneration.value)

    // Initialize with passphrase -> automatically unlocked and session opened.
    val unlockedState = controller.initializeWithPassphraseOnly("my-strong-vault-passphrase-99".toCharArray(), now)
    assertTrue(unlockedState is VaultState.Unlocked)
    assertEquals(1L, controller.sessionGeneration.value)
    unlockedState as VaultState.Unlocked
    assertEquals(now, unlockedState.unlockedAtElapsedMs)
    assertEquals(now, unlockedState.lastActivityElapsedMs)
    assertEquals(1, openedSessions.size)
    assertFalse(openedSessions[0].closed)
    assertFalse(openedSessions[0].openedKeyMaterial.isWiped())

    // Privileged blob key access succeeds while unlocked and returns 32-byte key.
    val keySize = controller.withUnlockedFileBlobKey(now + 10_000L) { it.size }
    assertEquals(32, keySize)
    val touchedState = controller.state.value as VaultState.Unlocked
    assertEquals(now, touchedState.unlockedAtElapsedMs)
    assertEquals(now + 10_000L, touchedState.lastActivityElapsedMs)

    // Explicit lock closes DB session and wipes DatabaseKeyMaterial.
    val lockedState = controller.lock(now + 15_000L)
    assertTrue(lockedState is VaultState.Locked)
    assertEquals(2L, controller.sessionGeneration.value)
    assertTrue("Locking vault must close active DB session", openedSessions[0].closed)
    assertTrue("Locking vault must wipe DatabaseKeyMaterial", openedSessions[0].openedKeyMaterial.isWiped())

    // Domain access while locked MUST throw VaultLockedException.
    var lockedError: VaultLockedException? = null
    try {
      controller.withUnlockedSession(now + 16_000L) { it }
    } catch (e: VaultLockedException) {
      lockedError = e
    }

    assertNotNull("Locked vault must block session access in domain layer", lockedError)

    // Unlock again, then advance clock past idle timeout -> automatic lock & wipe!
    val unlockOutcome = controller.unlockWithPassphrase("my-strong-vault-passphrase-99".toCharArray(), now + 20_000L)
    assertEquals(VaultUnlockOutcome.Success(VaultAuthMethod.PASSPHRASE_KDF), unlockOutcome)
    assertEquals(3L, controller.sessionGeneration.value)
    assertEquals(2, openedSessions.size)
    assertFalse(openedSessions[1].closed)

    val afterIdleTime = now + 20_000L + 60_001L
    var idleError: VaultLockedException? = null
    try {
      controller.withUnlockedFileBlobKey(afterIdleTime) { it.size }
    } catch (e: VaultLockedException) {
      idleError = e
    }
    assertNotNull("Idle timeout must auto-lock vault and reject access", idleError)
    assertTrue(controller.state.value is VaultState.Locked)
    assertEquals(4L, controller.sessionGeneration.value)
    assertTrue("Auto-lock must close DB session", openedSessions[1].closed)
    assertTrue("Auto-lock must wipe DatabaseKeyMaterial", openedSessions[1].openedKeyMaterial.isWiped())
  }

  @Test
  fun lock_waitsForSuspendingSessionOperationsBeforeClosingDatabase() = runBlocking {
    val dir = tempFolder.newFolder("vault_suspending_session")
    val controller = VaultSessionController(
      keyManager = VaultKeyManager(
        keystoreKekProvider = InMemoryFakeKeystore(),
        passphraseKeyWrapper = PassphraseKeyWrapper(),
        envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
        lockoutController = PersistedVaultLockoutController(
          FileLockoutStateStore(File(dir, "lockout.properties")),
        ),
      ),
      sessionOpener = { keyMaterial -> FakeSession(keyMaterial) },
      monotonicClock = { 100_000L },
    )
    controller.initializeWithPassphraseOnly(
      "suspending-session-test-passphrase".toCharArray(),
      nowElapsedMs = 100_000L,
    )

    val operationStarted = CompletableDeferred<Unit>()
    val finishOperation = CompletableDeferred<Unit>()
    val operation = async(Dispatchers.IO) {
      controller.withUnlockedSessionSuspending(nowElapsedMs = 100_001L) { session ->
        operationStarted.complete(Unit)
        finishOperation.await()
        session
      }
    }

    try {
      operationStarted.await()
      val lockStarted = CompletableDeferred<Unit>()
      val lock = async(Dispatchers.Default) {
        lockStarted.complete(Unit)
        controller.lock(nowElapsedMs = 100_002L)
      }
      lockStarted.await()
      yield()
      assertFalse("Lock must wait for active database operations", lock.isCompleted)

      finishOperation.complete(Unit)
      operation.await()
      assertTrue(lock.await() is VaultState.Locked)
    } finally {
      finishOperation.complete(Unit)
      controller.close()
    }
  }

  @Test
  fun keystoreInvalidationWithoutPassphrase_transitionsHonestlyToRecoveryRequired() {
    val dir = tempFolder.newFolder("vault_recovery")
    val keystore = InMemoryFakeKeystore()
    val keyManager = VaultKeyManager(
      keystoreKekProvider = keystore,
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
      lockoutController = PersistedVaultLockoutController(FileLockoutStateStore(File(dir, "lockout.properties"))),
    )
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { FakeSession(it) },
      monotonicClock = { 1_000L },
    )

    val enrollCipher = controller.prepareKeystoreEnrollmentCipher()
    controller.initializeWithAuthenticatedKeystoreCipher(enrollCipher, optionalPassphrase = null, nowElapsedMs = 1_000L)
    controller.lock(nowElapsedMs = 2_000L)

    // Simulate biometric re-enrollment invalidating the Keystore key with no passphrase fallback.
    keystore.invalidated = true
    val cipher = controller.prepareKeystoreUnlockCipher(nowElapsedMs = 3_000L)
    assertNull(cipher)
    assertEquals(
      VaultState.RecoveryRequired(VaultRecoveryReason.KEYSTORE_KEY_PERMANENTLY_INVALIDATED_NO_PASSPHRASE),
      controller.state.value,
    )
  }

  @Test
  fun idleTimeout_wallClockSetBackDoesNotExtendTimeout_monotonicAdvanceExpiresSession() {
    val dir = tempFolder.newFolder("vault_idle_monotonic")
    var monotonicNow = 100_000L
    var wallClockNow = 1_700_000_000_000L
    val keyManager = VaultKeyManager(
      keystoreKekProvider = InMemoryFakeKeystore(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(dir, "lockout.properties")),
        monotonicClock = { monotonicNow },
        legacyMigrationWallClock = { wallClockNow },
      ),
    )
    val openedSessions = mutableListOf<FakeSession>()
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { FakeSession(it).also(openedSessions::add) },
      idleTimeoutMs = 60_000L,
      monotonicClock = { monotonicNow },
    )

    controller.initializeWithPassphraseOnly("my-strong-vault-passphrase-99".toCharArray())
    assertTrue(controller.state.value is VaultState.Unlocked)

    // Set wall clock back by 2 hours while monotonic clock advances 30s (within timeout).
    wallClockNow -= 2L * 60L * 60L * 1000L
    monotonicNow += 30_000L
    assertFalse("Session must stay unlocked before monotonic idle timeout", controller.checkIdleTimeout())
    assertTrue(controller.state.value is VaultState.Unlocked)

    // Set wall clock back another 2 hours while monotonic clock crosses 60s idle timeout.
    wallClockNow -= 2L * 60L * 60L * 1000L
    monotonicNow += 30_000L
    assertTrue(
      "Setting wall clock back must not extend idle timeout once monotonic time passes limit",
      controller.checkIdleTimeout(),
    )
    assertTrue(controller.state.value is VaultState.Locked)
    assertTrue(openedSessions[0].closed)
    assertTrue(openedSessions[0].openedKeyMaterial.isWiped())
  }

  @Test
  fun idleTimeout_monotonicClockRollbackOnReboot_expiresSessionImmediately() {
    val dir = tempFolder.newFolder("vault_idle_reboot")
    var monotonicNow = 500_000L
    val keyManager = VaultKeyManager(
      keystoreKekProvider = InMemoryFakeKeystore(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(dir, "lockout.properties")),
        monotonicClock = { monotonicNow },
      ),
    )
    val openedSessions = mutableListOf<FakeSession>()
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { FakeSession(it).also(openedSessions::add) },
      idleTimeoutMs = 60_000L,
      monotonicClock = { monotonicNow },
    )

    controller.initializeWithPassphraseOnly("my-strong-vault-passphrase-99".toCharArray())
    assertTrue(controller.state.value is VaultState.Unlocked)

    // Monotonic clock resets below lastActivityElapsedMs (reboot): treat session as expired.
    monotonicNow = 1_000L
    assertTrue("Backward monotonic jump must expire session", controller.checkIdleTimeout())
    assertTrue(controller.state.value is VaultState.Locked)
    assertTrue(openedSessions[0].closed)
    assertTrue(openedSessions[0].openedKeyMaterial.isWiped())
  }

  @Test
  fun updateIdleTimeoutMs_loweringBelowCurrentIdleDuration_locksVaultImmediatelyAndWipesKeys() {
    val dir = tempFolder.newFolder("vault_idle_lower_lock_now")
    var monotonicNow = 100_000L
    val keyManager = VaultKeyManager(
      keystoreKekProvider = InMemoryFakeKeystore(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(dir, "lockout.properties")),
        monotonicClock = { monotonicNow },
      ),
    )
    val openedSessions = mutableListOf<FakeSession>()
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { FakeSession(it).also(openedSessions::add) },
      idleTimeoutMs = 15L * 60L * 1000L, // 15 minutes
      monotonicClock = { monotonicNow },
    )

    controller.initializeWithPassphraseOnly("my-strong-vault-passphrase-99".toCharArray(), monotonicNow)
    assertTrue(controller.state.value is VaultState.Unlocked)
    assertEquals(15L * 60L * 1000L, controller.currentIdleTimeoutMs())

    // Advance 3 minutes (still well within 15-minute timeout).
    monotonicNow += 3L * 60L * 1000L
    assertFalse(controller.checkIdleTimeout(monotonicNow))
    assertTrue(controller.state.value is VaultState.Unlocked)

    // Lower timeout to 1 minute -> elapsed idle (3m) >= new limit (1m) -> immediate lock & wipe!
    val lockedImmediately = controller.updateIdleTimeoutMs(60_000L, monotonicNow)
    assertTrue("Lowering timeout below current idle duration must lock immediately", lockedImmediately)
    assertEquals(60_000L, controller.currentIdleTimeoutMs())
    assertTrue(controller.state.value is VaultState.Locked)
    assertTrue("Immediate lock must close active DB session", openedSessions[0].closed)
    assertTrue("Immediate lock must wipe DatabaseKeyMaterial", openedSessions[0].openedKeyMaterial.isWiped())
  }

  @Test
  fun updateIdleTimeoutMs_loweringAboveCurrentIdleDuration_staysUnlockedUntilNewLimit() {
    val dir = tempFolder.newFolder("vault_idle_lower_later")
    var monotonicNow = 200_000L
    val keyManager = VaultKeyManager(
      keystoreKekProvider = InMemoryFakeKeystore(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
      lockoutController = PersistedVaultLockoutController(
        store = FileLockoutStateStore(File(dir, "lockout.properties")),
        monotonicClock = { monotonicNow },
      ),
    )
    val openedSessions = mutableListOf<FakeSession>()
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { FakeSession(it).also(openedSessions::add) },
      idleTimeoutMs = 30L * 60L * 1000L,
      monotonicClock = { monotonicNow },
    )

    controller.initializeWithPassphraseOnly("my-strong-vault-passphrase-99".toCharArray(), monotonicNow)

    // Advance 30 seconds, lower timeout to 1 minute -> remains unlocked.
    monotonicNow += 30_000L
    assertFalse(controller.updateIdleTimeoutMs(60_000L, monotonicNow))
    assertTrue(controller.state.value is VaultState.Unlocked)

    // Advance another 30 seconds (total 60s) -> locks under new 1-minute limit.
    monotonicNow += 30_000L
    assertTrue(controller.checkIdleTimeout(monotonicNow))
    assertTrue(controller.state.value is VaultState.Locked)
    assertTrue(openedSessions[0].closed)
    assertTrue(openedSessions[0].openedKeyMaterial.isWiped())
  }

  @Test
  fun startupRestoreRecoveryRequired_blocksUnlockAndPreservesRecoveryState() {
    val dir = tempFolder.newFolder("vault_startup_restore_recovery")
    var openedSessions = 0
    val controller = VaultSessionController(
      keyManager = VaultKeyManager(
        keystoreKekProvider = InMemoryFakeKeystore(),
        passphraseKeyWrapper = PassphraseKeyWrapper(),
        envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
        lockoutController = PersistedVaultLockoutController(
          FileLockoutStateStore(File(dir, "lockout.properties")),
        ),
      ),
      sessionOpener = { keyMaterial ->
        openedSessions += 1
        FakeSession(keyMaterial)
      },
      monotonicClock = { 0L },
      startupRecoveryRequired = true,
    )

    val expected = VaultState.RecoveryRequired(VaultRecoveryReason.RESTORE_RECOVERY_REQUIRED)
    assertEquals(expected, controller.state.value)
    assertNull(controller.prepareKeystoreUnlockCipher())
    assertEquals(
      VaultUnlockOutcome.VaultNotInitialized,
      controller.unlockWithPassphrase("valid-vault-passphrase-2026".toCharArray()),
    )
    assertEquals(expected, controller.refreshState())
    assertEquals(0, openedSessions)
  }

  @Test
  fun corruptedKeyEnvelope_entersRecoveryRequiredInsteadOfCrashing() {
    val dir = tempFolder.newFolder("vault_corrupt_env")
    val envFile = File(dir, "env.properties").apply {
      writeText("schema_version=1\npw.salt=!!!bad!!!\npw.iv=AAAA\npw.ct=AAAA\npw.iterations=600000\npw.kdf=PBKDF2WithHmacSHA256\n")
    }
    val keyManager = VaultKeyManager(
      keystoreKekProvider = InMemoryFakeKeystore(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(envFile),
      lockoutController = PersistedVaultLockoutController(FileLockoutStateStore(File(dir, "lockout.properties"))),
    )
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { FakeSession(it) },
      monotonicClock = { 0L },
    )

    assertEquals(
      VaultState.RecoveryRequired(VaultRecoveryReason.CORRUPTED_KEY_ENVELOPE),
      controller.state.value,
    )
  }

  @Test
  fun destructiveWipeGate_blocksConcurrentUnlock_untilWipeCompletes() = runBlocking {
    val dir = tempFolder.newFolder("vault_destructive_wipe_gate")
    val keyManager = VaultKeyManager(
      keystoreKekProvider = InMemoryFakeKeystore(),
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
      lockoutController = PersistedVaultLockoutController(
        FileLockoutStateStore(File(dir, "lockout.properties")),
      ),
    )
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { FakeSession(it) },
      monotonicClock = { 10_000L },
    )
    controller.initializeWithPassphraseOnly("destructive-wipe-gate-passphrase".toCharArray())

    val wipeEntered = CompletableDeferred<Unit>()
    val finishWipe = CompletableDeferred<Unit>()
    val wipe = async(Dispatchers.Default) {
      controller.withDestructiveWipeGate {
        wipeEntered.complete(Unit)
        runBlocking { finishWipe.await() }
        keyManager.resetVaultKeys()
      }
    }

    try {
      wipeEntered.await()
      val unlock = async(Dispatchers.Default) {
        controller.unlockWithPassphrase("destructive-wipe-gate-passphrase".toCharArray())
      }
      yield()
      assertFalse("Unlock must not enter while destructive wipe holds the lifecycle gate", unlock.isCompleted)

      finishWipe.complete(Unit)
      wipe.await()
      assertEquals(VaultUnlockOutcome.VaultNotInitialized, unlock.await())
      assertTrue(controller.state.value is VaultState.Uninitialized)
    } finally {
      finishWipe.complete(Unit)
      controller.close()
    }
  }

  @Test
  fun destructiveWipeFailure_keepsVaultRecoveryRequiredAndBlocksUnlock() {
    val dir = tempFolder.newFolder("vault_destructive_wipe_failure")
    val controller = VaultSessionController(
      keyManager = VaultKeyManager(
        keystoreKekProvider = InMemoryFakeKeystore(),
        passphraseKeyWrapper = PassphraseKeyWrapper(),
        envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
        lockoutController = PersistedVaultLockoutController(
          FileLockoutStateStore(File(dir, "lockout.properties")),
        ),
      ),
      sessionOpener = { FakeSession(it) },
      monotonicClock = { 10_000L },
    )
    controller.initializeWithPassphraseOnly("destructive-wipe-failure-passphrase".toCharArray())

    try {
      controller.withDestructiveWipeGate {
        throw IllegalStateException("injected wipe failure")
      }
    } catch (_: IllegalStateException) {
      // Expected: the durable coordinator keeps the intent for startup retry.
    }

    assertTrue(controller.state.value is VaultState.RecoveryRequired)
    assertEquals(
      VaultUnlockOutcome.VaultNotInitialized,
      controller.unlockWithPassphrase("destructive-wipe-failure-passphrase".toCharArray()),
    )
    controller.close()
  }

  @Test
  fun markRestoreRecoveryRequired_locksVaultAndBlocksRefreshAndUnlock() {
    val dir = tempFolder.newFolder("vault_runtime_recovery")
    val controller = VaultSessionController(
      keyManager = VaultKeyManager(
        keystoreKekProvider = InMemoryFakeKeystore(),
        passphraseKeyWrapper = PassphraseKeyWrapper(),
        envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "env.properties")),
        lockoutController = PersistedVaultLockoutController(
          FileLockoutStateStore(File(dir, "lockout.properties")),
        ),
      ),
      sessionOpener = { FakeSession(it) },
      monotonicClock = { 10_000L },
    )
    controller.initializeWithPassphraseOnly("runtime-recovery-passphrase-99".toCharArray())
    controller.markRestoreRecoveryRequired()

    assertTrue(controller.state.value is VaultState.RecoveryRequired)
    assertTrue(controller.refreshState() is VaultState.RecoveryRequired)
    assertEquals(
      VaultUnlockOutcome.VaultNotInitialized,
      controller.unlockWithPassphrase("runtime-recovery-passphrase-99".toCharArray()),
    )
    controller.close()
  }

  @Test
  fun initializeWithPassphraseOnly_whenAlreadyInitialized_throwsAndPreservesEnvelope() {
    val dir = tempFolder.newFolder("vault_init_guard")
    val envFile = File(dir, "env.properties")
    val controller = VaultSessionController(
      keyManager = VaultKeyManager(
        keystoreKekProvider = InMemoryFakeKeystore(),
        passphraseKeyWrapper = PassphraseKeyWrapper(),
        envelopeStore = FileVaultKeyEnvelopeStore(envFile),
        lockoutController = PersistedVaultLockoutController(
          FileLockoutStateStore(File(dir, "lockout.properties")),
        ),
      ),
      sessionOpener = { FakeSession(it) },
      monotonicClock = { 10_000L },
    )
    controller.initializeWithPassphraseOnly("first-strong-passphrase-99".toCharArray())
    val originalEnvelopeBytes = envFile.readBytes()

    var rejected = false
    try {
      controller.initializeWithPassphraseOnly("second-strong-passphrase-99".toCharArray())
    } catch (_: IllegalStateException) {
      rejected = true
    }
    assertTrue("Second initializeWithPassphraseOnly must be rejected", rejected)
    assertTrue(
      "Existing key envelope must remain unchanged",
      originalEnvelopeBytes.contentEquals(envFile.readBytes()),
    )
    controller.close()
  }
}
