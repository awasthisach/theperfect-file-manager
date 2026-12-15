package com.theperfect.feature.vault

import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.model.VaultCatalogRepository
import com.theperfect.core.model.VaultFolder
import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.VaultTag
import com.theperfect.core.model.security.VaultAuthMethod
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
import com.theperfect.core.security.PassphrasePolicy
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultBlobCipher
import com.theperfect.core.security.VaultCryptoConstants
import com.theperfect.core.security.VaultKeyManager
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * JVM unit tests for Item U2 biometric unlock, dual-envelope setup, lockout enforcement,
 * Keystore invalidation recovery, passphrase-only vault migration, and API 26-29 vs 30+ policy.
 */
class VaultBiometricUnlockTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class InMemoryCatalog : VaultCatalogRepository {
    private val folders = MutableStateFlow<Map<String, VaultFolder>>(emptyMap())
    private val items = MutableStateFlow<Map<String, VaultItemRecord>>(emptyMap())
    private val tags = MutableStateFlow<Map<String, VaultTag>>(emptyMap())

    override fun observeFolders(): Flow<List<VaultFolder>> = folders.map { it.values.toList() }

    override fun observeItemsInFolder(
      folderId: String,
      includeTrashed: Boolean,
    ): Flow<List<VaultItemRecord>> = items.map { map ->
      map.values.filter { it.folderId == folderId && (includeTrashed || !it.isTrashed) }
    }

    override fun observeTagsForItem(itemId: String): Flow<List<VaultTag>> = tags.map { emptyList() }

    override suspend fun upsertFolder(folder: VaultFolder) {
      folders.value = folders.value + (folder.id to folder)
    }

    override suspend fun upsertItem(item: VaultItemRecord) {
      require(folders.value.containsKey(item.folderId))
      items.value = items.value + (item.id to item)
    }

    override suspend fun markItemTrashed(itemId: String, trashedAtEpochMs: Long) {
      val current = items.value[itemId] ?: return
      items.value = items.value + (itemId to current.copy(isTrashed = true, trashedAtEpochMs = trashedAtEpochMs))
    }

    override suspend fun upsertTag(tag: VaultTag) {
      tags.value = tags.value + (tag.id to tag)
    }

    override suspend fun attachTagToItem(itemId: String, tagId: String) = Unit

    override suspend fun deleteFolder(folderId: String) {
      folders.value = folders.value - folderId
    }

    override suspend fun deleteItem(itemId: String) {
      items.value = items.value - itemId
    }
  }

  private class FakeVaultSession(
    val keyMaterial: DatabaseKeyMaterial,
    val catalog: VaultCatalogRepository,
  ) : Closeable {
    var closed: Boolean = false
      private set

    override fun close() {
      closed = true
    }
  }

  private class FakeKeystoreKekProvider : KeystoreKekProvider {
    override val keyAlias: String = AndroidKeystoreKekProvider.DEFAULT_KEY_ALIAS
    override val requiresUserAuthentication: Boolean = true
    private var secretKey: SecretKey? = null
    var permanentlyInvalidated: Boolean = false

    override fun hasKey(): Boolean = secretKey != null

    override fun generateAuthBoundKey() {
      secretKey = KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()
      permanentlyInvalidated = false
    }

    override fun deleteKey() {
      secretKey = null
      permanentlyInvalidated = false
    }

    override fun createEncryptCipher(): Cipher {
      if (permanentlyInvalidated) throw KeystoreKeyInvalidatedException()
      val key = requireNotNull(secretKey)
      val iv = ByteArray(VaultCryptoConstants.GCM_IV_BYTES).also { SecureRandom().nextBytes(it) }
      return Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION).apply {
        init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv))
      }
    }

    override fun createDecryptCipher(iv: ByteArray): Cipher {
      if (permanentlyInvalidated) throw KeystoreKeyInvalidatedException()
      val key = requireNotNull(secretKey)
      return Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION).apply {
        init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv))
      }
    }

    override fun wrapDek(authenticatedCipher: Cipher, dekBytes: ByteArray): KeystoreWrappedDek {
      authenticatedCipher.updateAAD(AndroidKeystoreKekProvider.KEYSTORE_WRAP_AAD)
      return KeystoreWrappedDek(
        keyAlias = keyAlias,
        iv = authenticatedCipher.iv.copyOf(),
        ciphertextWithTag = authenticatedCipher.doFinal(dekBytes),
      )
    }

    override fun unwrapDek(authenticatedCipher: Cipher, wrapped: KeystoreWrappedDek): ByteArray {
      if (permanentlyInvalidated) throw KeystoreKeyInvalidatedException()
      authenticatedCipher.updateAAD(AndroidKeystoreKekProvider.KEYSTORE_WRAP_AAD)
      return authenticatedCipher.doFinal(wrapped.ciphertextWithTag)
    }
  }

  private class FakeBiometricAuthGateway(
    var capability: BiometricCapability = BiometricCapability.AVAILABLE,
    var handler: (BiometricAuthRequest) -> BiometricAuthResult = { req ->
      BiometricAuthResult.Success(req.cipher)
    },
  ) : BiometricAuthGateway {
    var authenticateCallCount: Int = 0
      private set
    val recordedPurposes: MutableList<BiometricAuthPurpose> = mutableListOf()

    override fun checkCapability(): BiometricCapability = capability

    override suspend fun authenticate(request: BiometricAuthRequest): BiometricAuthResult {
      authenticateCallCount += 1
      recordedPurposes.add(request.purpose)
      return handler(request)
    }
  }

  private data class TestHarness(
    val dir: File,
    val envelopeStore: FileVaultKeyEnvelopeStore,
    val lockoutStore: FileLockoutStateStore,
    val fakeKeystore: FakeKeystoreKekProvider,
    val keyManager: VaultKeyManager,
    val controller: VaultSessionController<FakeVaultSession>,
    val viewModel: VaultUiViewModel<FakeVaultSession>,
    val clock: () -> Long,
    val advanceClock: (Long) -> Unit,
  )

  private fun createHarness(name: String): TestHarness {
    val dir = tempFolder.newFolder(name)
    val securityDir = File(dir, "vault_security")
    val blobsDir = File(dir, "vault")
    val envelopeStore = FileVaultKeyEnvelopeStore(File(securityDir, "key_envelopes.properties"))
    val lockoutStore = FileLockoutStateStore(File(securityDir, "lockout_state.properties"))
    val fakeKeystore = FakeKeystoreKekProvider()
    val catalog = InMemoryCatalog()
    var nowElapsed = 100_000L

    val keyManager = VaultKeyManager(
      keystoreKekProvider = fakeKeystore,
      passphraseKeyWrapper = PassphraseKeyWrapper(iterations = 10_000),
      envelopeStore = envelopeStore,
      lockoutController = PersistedVaultLockoutController(
        store = lockoutStore,
        monotonicClock = { nowElapsed },
      ),
    )
    val controller = VaultSessionController(
      keyManager = keyManager,
      sessionOpener = { keyMaterial -> FakeVaultSession(keyMaterial, catalog) },
      monotonicClock = { nowElapsed },
    )
    val viewModel = VaultUiViewModel(
      sessionController = controller,
      catalogExtractor = { it.catalog },
      blobCipher = VaultBlobCipher(),
      vaultBlobsDir = blobsDir,
      ioDispatcher = Dispatchers.IO,
      clockEpochMs = { 1_700_000_000_000L },
      idGenerator = { "note-u2-01" },
    )
    return TestHarness(
      dir = dir,
      envelopeStore = envelopeStore,
      lockoutStore = lockoutStore,
      fakeKeystore = fakeKeystore,
      keyManager = keyManager,
      controller = controller,
      viewModel = viewModel,
      clock = { nowElapsed },
      advanceClock = { delta -> nowElapsed += delta },
    )
  }

  private suspend fun awaitCondition(
    timeoutMs: Long = 2_000L,
    predicate: () -> Boolean,
  ) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!predicate() && System.currentTimeMillis() < deadline) {
      delay(15L)
    }
    assertTrue("Condition was not satisfied within ${timeoutMs}ms", predicate())
  }

  // (a) New vault: both ks.* and pw.* created; weak passphrase rejected before launching biometric prompt.
  @Test
  fun newVaultWithBiometric_writesBothEnvelopes_andRejectsWeakPassphraseBeforePrompt() = runBlocking {
    val harness = createHarness("u2_new_vault")
    val gateway = FakeBiometricAuthGateway()
    try {
      // Weak 6-digit PIN is rejected immediately without launching biometric prompt.
      val weakPin = "123456".toCharArray()
      val weakPinConfirm = "123456".toCharArray()
      val pinRejected = harness.viewModel.setupPassphraseWithBiometric(weakPin, weakPinConfirm, gateway)
      assertFalse(pinRejected)
      assertEquals(0, gateway.authenticateCallCount)
      assertEquals(
        VaultUiError.WeakPassphrase(PassphrasePolicy.REASON_DIGITS_ONLY_PIN_FORBIDDEN),
        harness.viewModel.uiState.value.error,
      )
      assertTrue("Weak passphrase buffer must be wiped", weakPin.all { it == '\u0000' })
      assertTrue("Weak confirm buffer must be wiped", weakPinConfirm.all { it == '\u0000' })
      assertNull(harness.envelopeStore.read())

      // Strong recovery passphrase + biometric writes both ks.* and pw.*.
      val strong = "amber-cedar-84-recovery!".toCharArray()
      val confirm = "amber-cedar-84-recovery!".toCharArray()
      val ok = harness.viewModel.setupPassphraseWithBiometric(strong, confirm, gateway)
      assertTrue(ok)
      assertEquals(1, gateway.authenticateCallCount)
      assertEquals(listOf(BiometricAuthPurpose.ENROLL_VAULT_KEY), gateway.recordedPurposes)
      assertTrue("Strong passphrase buffer must be wiped", strong.all { it == '\u0000' })
      assertTrue("Strong confirm buffer must be wiped", confirm.all { it == '\u0000' })

      val envelopes = harness.envelopeStore.read()
      assertNotNull(envelopes)
      assertNotNull("ks.* envelope must be persisted", envelopes!!.keystoreWrappedDek)
      assertNotNull("pw.* recovery envelope must be persisted", envelopes.passphraseWrappedDek)
      val unlocked = harness.viewModel.uiState.value.vaultState as VaultState.Unlocked
      assertEquals(VaultAuthMethod.KEYSTORE_AUTH_BOUND, unlocked.authMethod)
    } finally {
      harness.viewModel.close()
    }
  }

  // (b) Biometric unlock succeeds -> opens session and resets failed attempts to 0.
  @Test
  fun biometricUnlock_successOpensSession_andResetsFailedAttemptsToZero() = runBlocking {
    val harness = createHarness("u2_unlock_success")
    val gateway = FakeBiometricAuthGateway()
    try {
      assertTrue(
        harness.viewModel.setupPassphraseWithBiometric(
          "harbor-quartz-77-vault!".toCharArray(),
          "harbor-quartz-77-vault!".toCharArray(),
          gateway,
        ),
      )
      val created = harness.viewModel.addEncryptedNote("Secret", "Biometric verified payload")
      assertNotNull(created)
      harness.viewModel.lock()

      // Record 2 wrong passphrase attempts (still below cooldown threshold of 5).
      repeat(2) {
        val wrong = harness.viewModel.unlockWithPassphrase("wrong-passphrase-attempt!".toCharArray())
        assertTrue(wrong is VaultUnlockOutcome.InvalidCredentials)
      }
      assertEquals(2, harness.keyManager.currentLockoutStatus(harness.clock()).failedAttempts)

      // Biometric unlock succeeds, opens session, restores items, and resets failedAttempts to 0.
      val outcome = harness.viewModel.unlockWithBiometric(gateway)
      assertEquals(VaultUnlockOutcome.Success(VaultAuthMethod.KEYSTORE_AUTH_BOUND), outcome)
      assertEquals(0, harness.keyManager.currentLockoutStatus(harness.clock()).failedAttempts)
      assertTrue(harness.viewModel.uiState.value.vaultState is VaultState.Unlocked)
      awaitCondition { harness.viewModel.uiState.value.items.size == 1 }
      assertEquals("Secret", harness.viewModel.uiState.value.items.single().displayName)
    } finally {
      harness.viewModel.close()
    }
  }

  // (c) Cancel does not increment lockout counter; cipher failure DOES increment lockout counter.
  @Test
  fun biometricCancel_doesNotIncrementLockout_whileCipherFailureDoes() = runBlocking {
    val harness = createHarness("u2_cancel_vs_fail")
    val enrollGateway = FakeBiometricAuthGateway()
    try {
      assertTrue(
        harness.viewModel.setupPassphraseWithBiometric(
          "cobalt-ridge-55-vault!".toCharArray(),
          "cobalt-ridge-55-vault!".toCharArray(),
          enrollGateway,
        ),
      )
      harness.viewModel.lock()

      // User cancels BiometricPrompt (or taps negative button) -> failedAttempts stays 0.
      val cancelGateway = FakeBiometricAuthGateway(handler = { BiometricAuthResult.Cancelled })
      val cancelOutcome = harness.viewModel.unlockWithBiometric(cancelGateway)
      assertNull(cancelOutcome)
      assertEquals(1, cancelGateway.authenticateCallCount)
      assertEquals(0, harness.keyManager.currentLockoutStatus(harness.clock()).failedAttempts)
      assertNull(harness.viewModel.uiState.value.error)

      // Returning a cipher initialized with the wrong AES key triggers AEAD unwrap failure -> increments lockout.
      val wrongKey = KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()
      val badCipherGateway = FakeBiometricAuthGateway(
        handler = { req ->
          val badCipher = Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, wrongKey, GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, req.cipher.iv))
          }
          BiometricAuthResult.Success(badCipher)
        },
      )
      val failOutcome = harness.viewModel.unlockWithBiometric(badCipherGateway)
      assertTrue(failOutcome is VaultUnlockOutcome.InvalidCredentials)
      assertEquals(1, harness.keyManager.currentLockoutStatus(harness.clock()).failedAttempts)
      assertEquals(1, harness.lockoutStore.read().failedAttempts)
    } finally {
      harness.viewModel.close()
    }
  }

  // (d) During active cooldown, BiometricPrompt must NEVER be launched.
  @Test
  fun duringActiveLockoutCooldown_biometricPromptIsNotLaunched() = runBlocking {
    val harness = createHarness("u2_cooldown_blocks_prompt")
    val enrollGateway = FakeBiometricAuthGateway()
    try {
      assertTrue(
        harness.viewModel.setupPassphraseWithBiometric(
          "granite-meadow-39-vault!".toCharArray(),
          "granite-meadow-39-vault!".toCharArray(),
          enrollGateway,
        ),
      )
      harness.viewModel.lock()

      // Trigger 5 failed attempts to enter 30s persisted cooldown.
      repeat(5) {
        harness.viewModel.unlockWithPassphrase("wrong-passphrase-trigger!".toCharArray())
      }
      assertTrue(harness.keyManager.currentLockoutStatus(harness.clock()).isLockedOut)

      val blockedGateway = FakeBiometricAuthGateway()
      val outcome = harness.viewModel.unlockWithBiometric(blockedGateway)
      assertTrue("Must return LockedOut during cooldown", outcome is VaultUnlockOutcome.LockedOut)
      assertEquals(
        "BiometricPrompt must NOT be launched during cooldown",
        0,
        blockedGateway.authenticateCallCount,
      )
      assertTrue(harness.viewModel.uiState.value.error is VaultUiError.LockedOut)
    } finally {
      harness.viewModel.close()
    }
  }

  // (e) Temporary and permanent hardware lockout both surface VaultUiError.HardwareBiometricLockout.
  @Test
  fun hardwareBiometricLockout_temporaryAndPermanent_surfaceHonestError() = runBlocking {
    val harness = createHarness("u2_hw_lockout")
    val enrollGateway = FakeBiometricAuthGateway()
    try {
      assertTrue(
        harness.viewModel.setupPassphraseWithBiometric(
          "timber-canyon-61-vault!".toCharArray(),
          "timber-canyon-61-vault!".toCharArray(),
          enrollGateway,
        ),
      )
      harness.viewModel.lock()

      val tempGateway = FakeBiometricAuthGateway(
        handler = { BiometricAuthResult.HardwareLockout(permanent = false) },
      )
      val tempOutcome = harness.viewModel.unlockWithBiometric(tempGateway)
      assertEquals(VaultUnlockOutcome.HardwareLockout(permanent = false), tempOutcome)
      assertEquals(
        VaultUiError.HardwareBiometricLockout(permanent = false),
        harness.viewModel.uiState.value.error,
      )

      val permGateway = FakeBiometricAuthGateway(
        handler = { BiometricAuthResult.HardwareLockout(permanent = true) },
      )
      val permOutcome = harness.viewModel.unlockWithBiometric(permGateway)
      assertEquals(VaultUnlockOutcome.HardwareLockout(permanent = true), permOutcome)
      assertEquals(
        VaultUiError.HardwareBiometricLockout(permanent = true),
        harness.viewModel.uiState.value.error,
      )
      assertFalse(harness.keyManager.currentLockoutStatus(harness.clock()).autoWipeEnabled)
    } finally {
      harness.viewModel.close()
    }
  }

  // (f) Keystore invalidated with passphrase -> stays Locked & recoverable; without passphrase -> RecoveryRequired.
  @Test
  fun keystoreInvalidation_staysLockedWhenPassphraseExists_andEntersRecoveryRequiredWhenAbsent() = runBlocking {
    // Case 1: Dual wrap (ks.* + pw.*) -> invalidated key stays Locked, passphrase still unlocks.
    val withPass = createHarness("u2_inv_with_pass")
    val gateway = FakeBiometricAuthGateway()
    try {
      val recoveryPass = "summit-glacier-48-vault!"
      assertTrue(
        withPass.viewModel.setupPassphraseWithBiometric(
          recoveryPass.toCharArray(),
          recoveryPass.toCharArray(),
          gateway,
        ),
      )
      withPass.viewModel.lock()

      withPass.fakeKeystore.permanentlyInvalidated = true
      val invGateway = FakeBiometricAuthGateway()
      val invOutcome = withPass.viewModel.unlockWithBiometric(invGateway)
      assertEquals(
        VaultUnlockOutcome.KeyPermanentlyInvalidated(canRecoverWithPassphrase = true),
        invOutcome,
      )
      assertEquals(0, invGateway.authenticateCallCount)
      assertTrue(withPass.viewModel.uiState.value.vaultState is VaultState.Locked)
      assertEquals(VaultUiError.KeystoreInvalidated, withPass.viewModel.uiState.value.error)

      // Recovery passphrase still unlocks vault cleanly.
      val recovered = withPass.viewModel.unlockWithPassphrase(recoveryPass.toCharArray())
      assertEquals(VaultUnlockOutcome.Success(VaultAuthMethod.PASSPHRASE_KDF), recovered)
      assertTrue(withPass.viewModel.uiState.value.vaultState is VaultState.Unlocked)
    } finally {
      withPass.viewModel.close()
    }

    // Case 2: Keystore-only envelope (no pw.*) -> invalidated key enters RecoveryRequired.
    val noPass = createHarness("u2_inv_no_pass")
    try {
      val enrollCipher = noPass.controller.prepareKeystoreEnrollmentCipher()
      noPass.controller.initializeWithAuthenticatedKeystoreCipher(
        authenticatedEncryptCipher = enrollCipher,
        optionalPassphrase = null,
      )
      noPass.viewModel.lock()

      noPass.fakeKeystore.permanentlyInvalidated = true
      val invGateway = FakeBiometricAuthGateway()
      val invOutcome = noPass.viewModel.unlockWithBiometric(invGateway)
      assertEquals(
        VaultUnlockOutcome.KeyPermanentlyInvalidated(canRecoverWithPassphrase = false),
        invOutcome,
      )
      assertEquals(0, invGateway.authenticateCallCount)
      assertEquals(
        VaultState.RecoveryRequired(VaultRecoveryReason.KEYSTORE_KEY_PERMANENTLY_INVALIDATED_NO_PASSPHRASE),
        noPass.viewModel.uiState.value.vaultState,
      )
      assertEquals(VaultUiError.KeystoreInvalidated, noPass.viewModel.uiState.value.error)
    } finally {
      noPass.viewModel.close()
    }
  }

  // (g) Existing passphrase-only vault migration: pw.* byte-for-byte identical, ks.* added, both paths decrypt same plaintext.
  @Test
  fun existingPassphraseOnlyVaultMigration_preservesPwBytes_addsKs_andBothPathsDecryptSamePlaintext() = runBlocking {
    val harness = createHarness("u2_migration")
    try {
      val passphrase = "legacy-vault-passphrase-99!"
      assertTrue(
        harness.viewModel.setupPassphrase(
          passphrase.toCharArray(),
          passphrase.toCharArray(),
        ),
      )

      val expectedPlaintext = "Legacy encrypted note before biometric migration."
      val note = harness.viewModel.addEncryptedNote("Legacy Note", expectedPlaintext)
      assertNotNull(note)
      note!!

      val beforeEnvelopes = harness.envelopeStore.read()!!
      assertNull("Passphrase-only vault starts with no ks.* wrap", beforeEnvelopes.keystoreWrappedDek)
      val originalPw = beforeEnvelopes.passphraseWrappedDek!!
      val originalSalt = originalPw.salt.copyOf()
      val originalIv = originalPw.iv.copyOf()
      val originalCt = originalPw.ciphertextWithTag.copyOf()
      val originalIter = originalPw.iterations
      val originalAlg = originalPw.kdfAlgorithm

      // Cancelling migration leaves envelopes completely untouched.
      val cancelGateway = FakeBiometricAuthGateway(handler = { BiometricAuthResult.Cancelled })
      assertFalse(harness.viewModel.enableBiometricForUnlockedVault(cancelGateway))
      assertNull(harness.envelopeStore.read()!!.keystoreWrappedDek)

      // Successful migration adds ks.* while keeping pw.* byte-for-byte identical.
      val migrateGateway = FakeBiometricAuthGateway()
      assertTrue(harness.viewModel.enableBiometricForUnlockedVault(migrateGateway))
      assertEquals(listOf(BiometricAuthPurpose.ENROLL_VAULT_KEY), migrateGateway.recordedPurposes)

      val afterEnvelopes = harness.envelopeStore.read()!!
      assertNotNull("ks.* must be written after migration", afterEnvelopes.keystoreWrappedDek)
      val afterPw = afterEnvelopes.passphraseWrappedDek!!
      assertArrayEquals("pw.salt must remain byte-for-byte identical", originalSalt, afterPw.salt)
      assertArrayEquals("pw.iv must remain byte-for-byte identical", originalIv, afterPw.iv)
      assertArrayEquals("pw.ct must remain byte-for-byte identical", originalCt, afterPw.ciphertextWithTag)
      assertEquals(originalIter, afterPw.iterations)
      assertEquals(originalAlg, afterPw.kdfAlgorithm)

      // Lock -> unlock via Biometric -> decrypts identical original note plaintext.
      harness.viewModel.lock()
      val lockedState = harness.viewModel.uiState.value.vaultState as VaultState.Locked
      assertTrue(lockedState.hasKeystoreWrap)
      assertTrue(lockedState.hasPassphraseWrap)

      val bioUnlock = harness.viewModel.unlockWithBiometric(FakeBiometricAuthGateway())
      assertEquals(VaultUnlockOutcome.Success(VaultAuthMethod.KEYSTORE_AUTH_BOUND), bioUnlock)
      val bioPreview = harness.viewModel.openItemPreview(note)
      assertNotNull(bioPreview)
      assertEquals(expectedPlaintext, bioPreview!!.contentText)

      // Lock again -> unlock via recovery Passphrase -> decrypts identical original note plaintext.
      harness.viewModel.lock()
      val passUnlock = harness.viewModel.unlockWithPassphrase(passphrase.toCharArray())
      assertEquals(VaultUnlockOutcome.Success(VaultAuthMethod.PASSPHRASE_KDF), passUnlock)
      val passPreview = harness.viewModel.openItemPreview(note)
      assertNotNull(passPreview)
      assertEquals(expectedPlaintext, passPreview!!.contentText)
    } finally {
      harness.viewModel.close()
    }
  }

  // (h) API 30+ vs API 26-29 authenticator selection policy.
  @Test
  fun authenticatorSelector_enablesDeviceCredentialOnlyOnApi30Plus_andNegativeButtonOnApi26To29() {
    for (api in 26..29) {
      val policy = BiometricAuthenticatorSelector.selectForApiLevel(api)
      assertTrue("API $api must allow BIOMETRIC_STRONG", policy.allowBiometricStrong)
      assertFalse("API $api must NOT combine DEVICE_CREDENTIAL with CryptoObject", policy.allowDeviceCredential)
      assertTrue("API $api must provide negative recovery-passphrase button", policy.requiresNegativeButton)
      assertTrue("API $api must require CryptoObject", policy.usesCryptoObject)
    }

    for (api in listOf(30, 31, 33, 34, 35, 36)) {
      val policy = BiometricAuthenticatorSelector.selectForApiLevel(api)
      assertTrue("API $api must allow BIOMETRIC_STRONG", policy.allowBiometricStrong)
      assertTrue("API $api must allow DEVICE_CREDENTIAL fallback", policy.allowDeviceCredential)
      assertFalse("API $api must NOT set negative button when DEVICE_CREDENTIAL is enabled", policy.requiresNegativeButton)
      assertTrue("API $api must require CryptoObject", policy.usesCryptoObject)
    }
  }
}
