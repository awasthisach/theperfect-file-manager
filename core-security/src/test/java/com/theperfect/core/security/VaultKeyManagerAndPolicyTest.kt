package com.theperfect.core.security

import com.theperfect.core.model.security.VaultAuthMethod
import com.theperfect.core.model.security.VaultUnlockOutcome
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies VaultKeyManager workflows (Keystore + Passphrase + Lockout + Invalidation Recovery)
 * AND static security controls in core-security production code (fails if auth-binding is removed).
 */
class VaultKeyManagerAndPolicyTest {

  @get:Rule
  val tempFolder: TemporaryFolder = TemporaryFolder()

  private class FakeAuthBoundKeystoreProvider(
    override val keyAlias: String = AndroidKeystoreKekProvider.DEFAULT_KEY_ALIAS,
  ) : KeystoreKekProvider {
    override val requiresUserAuthentication: Boolean = true
    private var secretKey: SecretKey? = null
    var permanentlyInvalidated: Boolean = false

    override fun hasKey(): Boolean = secretKey != null

    override fun generateAuthBoundKey() {
      val gen = KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }
      secretKey = gen.generateKey()
      permanentlyInvalidated = false
    }

    override fun deleteKey() {
      secretKey = null
      permanentlyInvalidated = false
    }

    override fun createEncryptCipher(): Cipher {
      if (permanentlyInvalidated) throw KeystoreKeyInvalidatedException()
      val key = requireNotNull(secretKey) { "No key generated" }
      val iv = ByteArray(VaultCryptoConstants.GCM_IV_BYTES).also { SecureRandom().nextBytes(it) }
      return Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION).apply {
        init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv))
      }
    }

    override fun createDecryptCipher(iv: ByteArray): Cipher {
      if (permanentlyInvalidated) throw KeystoreKeyInvalidatedException()
      val key = requireNotNull(secretKey) { "No key generated" }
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

  @Test
  fun keyManager_initializesUnlocksEnforcesLockoutAndRecoversFromKeystoreInvalidation() {
    val dir = tempFolder.newFolder("vault_sec")
    val fakeKeystore = FakeAuthBoundKeystoreProvider()
    val manager = VaultKeyManager(
      keystoreKekProvider = fakeKeystore,
      passphraseKeyWrapper = PassphraseKeyWrapper(),
      envelopeStore = FileVaultKeyEnvelopeStore(File(dir, "envelopes.properties")),
      lockoutController = PersistedVaultLockoutController(FileLockoutStateStore(File(dir, "lockout.properties"))),
    )

    assertFalse(manager.isInitialized())
    val enrollCipher = manager.prepareKeystoreEnrollmentCipher()
    val initHandle = manager.initializeWithAuthenticatedKeystoreCipher(
      authenticatedEncryptCipher = enrollCipher,
      optionalPassphrase = "strong-recovery-passphrase-2026".toCharArray(),
    )
    val expectedDbKey = initHandle.copyDatabaseKeyBytes()
    initHandle.close()
    assertTrue(initHandle.isWiped())
    assertTrue(manager.isInitialized())

    // 1. Unlock via authenticated Keystore cipher returns identical derived DB key.
    val unlockCipher = manager.prepareKeystoreUnlockCipher()
    val ksResult = manager.unlockWithAuthenticatedKeystoreCipher(unlockCipher, nowElapsedMs = 10_000L)
    assertEquals(VaultUnlockOutcome.Success(VaultAuthMethod.KEYSTORE_AUTH_BOUND), ksResult.outcome)
    assertArrayEquals(expectedDbKey, ksResult.keyHandle!!.copyDatabaseKeyBytes())
    ksResult.keyHandle.close()

    // 2. Five wrong passphrases trigger persisted lockout; 6th attempt is blocked even with correct passphrase.
    var now = 20_000L
    repeat(4) {
      val fail = manager.unlockWithPassphrase("wrong-passphrase-attempt-00".toCharArray(), now)
      assertTrue(fail.outcome is VaultUnlockOutcome.InvalidCredentials)
      now += 1_000L
    }
    val fifth = manager.unlockWithPassphrase("wrong-passphrase-attempt-05".toCharArray(), now)
    assertTrue("5th failure must trigger LockedOut", fifth.outcome is VaultUnlockOutcome.LockedOut)

    val blockedCorrect = manager.unlockWithPassphrase("strong-recovery-passphrase-2026".toCharArray(), now + 5_000L)
    assertTrue("Active lockout must block attempts before cooldown ends", blockedCorrect.outcome is VaultUnlockOutcome.LockedOut)

    // 3. Simulate biometric enrollment change -> Keystore key invalidated, recover via passphrase and re-wrap!
    fakeKeystore.permanentlyInvalidated = true
    var invalidatedThrown = false
    try {
      manager.prepareKeystoreUnlockCipher()
    } catch (_: KeystoreKeyInvalidatedException) {
      invalidatedThrown = true
    }
    assertTrue("Invalidated Keystore key must surface KeystoreKeyInvalidatedException", invalidatedThrown)

    // After lockout window expires, unlock with passphrase succeeds and re-wraps Keystore key.
    val recovered = manager.unlockWithPassphrase("strong-recovery-passphrase-2026".toCharArray(), now + 35_000L)
    assertEquals(VaultUnlockOutcome.Success(VaultAuthMethod.PASSPHRASE_KDF), recovered.outcome)
    assertNotNull(recovered.keyHandle)
    assertArrayEquals(expectedDbKey, recovered.keyHandle!!.copyDatabaseKeyBytes())

    val freshEnrollCipher = manager.prepareKeystoreEnrollmentCipher()
    manager.rewrapKeystoreWithActiveHandle(recovered.keyHandle, freshEnrollCipher)
    recovered.keyHandle.close()

    val postRecoveryCipher = manager.prepareKeystoreUnlockCipher()
    val postRecovery = manager.unlockWithAuthenticatedKeystoreCipher(postRecoveryCipher, nowElapsedMs = now + 40_000L)
    assertEquals(VaultUnlockOutcome.Success(VaultAuthMethod.KEYSTORE_AUTH_BOUND), postRecovery.outcome)
    assertArrayEquals(expectedDbKey, postRecovery.keyHandle!!.copyDatabaseKeyBytes())
    postRecovery.keyHandle.close()

    // 4. Hardware lockout surfaced honestly.
    assertEquals(VaultUnlockOutcome.HardwareLockout(permanent = true), manager.reportHardwareBiometricLockout(true))
  }

  @Test
  fun staticCheck_coreSecurity_enforcesAuthBoundKeystoreNoSecretsNoLoggingAndNoNetwork() {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val root = if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile

    val keystoreSrc = File(
      root,
      "core-security/src/main/java/com/theperfect/core/security/AndroidKeystoreKekProvider.kt",
    ).readText()
    assertTrue(
      "OD-05 control missing: setUserAuthenticationRequired(true) must remain enabled",
      keystoreSrc.contains("setUserAuthenticationRequired(true)"),
    )
    assertTrue(
      "OD-05 control missing: setInvalidatedByBiometricEnrollment(true) must remain enabled",
      keystoreSrc.contains("setInvalidatedByBiometricEnrollment(true)"),
    )
    assertTrue(
      "OD-05 control missing: KeyPermanentlyInvalidatedException must be explicitly handled",
      keystoreSrc.contains("KeyPermanentlyInvalidatedException"),
    )

    val mainDir = File(root, "core-security/src/main")
    val ktFiles = mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    assertTrue("Expected core-security production Kotlin files", ktFiles.size >= 5)

    val forbiddenTokens = listOf(
      "android.util.Log",
      "println(",
      "java.net.",
      "okhttp3",
      "retrofit2",
      "setUserAuthenticationRequired(false)",
    )
    for (file in ktFiles) {
      val text = file.readText()
      for (token in forbiddenTokens) {
        assertFalse("Forbidden token '$token' found in ${file.path}", text.contains(token))
      }
    }
  }

  @Test
  fun envelopeStore_corruptedOrPartialFile_throwsCorruptedKeyEnvelopeException() {
    val dir = tempFolder.newFolder("corrupt_env")
    val emptyFile = File(dir, "empty.properties").apply { writeText("") }
    var emptyErr: CorruptedKeyEnvelopeException? = null
    try {
      FileVaultKeyEnvelopeStore(emptyFile).read()
    } catch (e: CorruptedKeyEnvelopeException) {
      emptyErr = e
    }
    assertTrue("Empty envelope file must throw CorruptedKeyEnvelopeException", emptyErr != null)

    val badBase64 = File(dir, "bad_b64.properties").apply {
      writeText("schema_version=1\nks.alias=a\nks.iv=!!!not-base64!!!\nks.ct=AAAA\n")
    }
    var b64Err: CorruptedKeyEnvelopeException? = null
    try {
      FileVaultKeyEnvelopeStore(badBase64).read()
    } catch (e: CorruptedKeyEnvelopeException) {
      b64Err = e
    }
    assertTrue("Invalid Base64 must throw CorruptedKeyEnvelopeException", b64Err != null)

    val partialPw = File(dir, "partial_pw.properties").apply {
      writeText("schema_version=1\npw.salt=AAAA\n")
    }
    var partialErr: CorruptedKeyEnvelopeException? = null
    try {
      FileVaultKeyEnvelopeStore(partialPw).read()
    } catch (e: CorruptedKeyEnvelopeException) {
      partialErr = e
    }
    assertTrue("Partial passphrase wrap must throw CorruptedKeyEnvelopeException", partialErr != null)
  }

  @Test
  fun envelopeStore_oversizedFile_throwsCorruptedKeyEnvelopeException() {
    val dir = tempFolder.newFolder("oversized_env")
    val hugeFile = File(dir, "huge.properties").apply {
      writeText("schema_version=1\n# " + "X".repeat(FileVaultKeyEnvelopeStore.MAX_ENVELOPE_BYTES))
    }
    var err: CorruptedKeyEnvelopeException? = null
    try {
      FileVaultKeyEnvelopeStore(hugeFile).read()
    } catch (e: CorruptedKeyEnvelopeException) {
      err = e
    }
    assertTrue("Oversized envelope file must throw CorruptedKeyEnvelopeException", err != null)
  }

  @Test
  fun passphraseWrapper_rejectsOversizedSaltAndUnexpectedCiphertextLength() {
    val wrapper = PassphraseKeyWrapper()
    val validIv = ByteArray(VaultCryptoConstants.GCM_IV_BYTES) { 1 }
    val validCt = ByteArray(VaultCryptoConstants.MASTER_DEK_BYTES + VaultCryptoConstants.GCM_TAG_BYTES) { 2 }
    val validSalt = ByteArray(PassphraseKeyWrapper.SALT_BYTES) { 3 }

    val badSalt = PassphraseWrappedDek(
      salt = ByteArray(PassphraseKeyWrapper.MAX_SALT_BYTES + 1) { 4 },
      iv = validIv,
      ciphertextWithTag = validCt,
      iterations = PassphraseKeyWrapper.DEFAULT_ITERATIONS,
      kdfAlgorithm = PassphraseKeyWrapper.KDF_ALGORITHM,
    )
    var saltErr: com.theperfect.core.model.security.VaultTamperException? = null
    try {
      wrapper.unwrapDek("strong-pass-2026".toCharArray(), badSalt)
    } catch (e: com.theperfect.core.model.security.VaultTamperException) {
      saltErr = e
    }
    assertTrue("Oversized salt must throw VaultTamperException", saltErr != null)

    val badCt = PassphraseWrappedDek(
      salt = validSalt,
      iv = validIv,
      ciphertextWithTag = ByteArray(validCt.size + 1) { 5 },
      iterations = PassphraseKeyWrapper.DEFAULT_ITERATIONS,
      kdfAlgorithm = PassphraseKeyWrapper.KDF_ALGORITHM,
    )
    var ctErr: com.theperfect.core.model.security.VaultTamperException? = null
    try {
      wrapper.unwrapDek("strong-pass-2026".toCharArray(), badCt)
    } catch (e: com.theperfect.core.model.security.VaultTamperException) {
      ctErr = e
    }
    assertTrue("Unexpected ciphertext length must throw VaultTamperException", ctErr != null)
  }
}
