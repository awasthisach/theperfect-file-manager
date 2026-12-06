package com.theperfect.core.security

import com.theperfect.core.model.security.VaultTamperException
import com.theperfect.core.model.security.WeakPassphraseException
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassphrasePolicyAndWrapperTest {

  @Test
  fun passphrasePolicy_rejects4To6DigitPinsLongNumericPinsShortAndRepeatedStrings() {
    val rejectedCases = listOf(
      "1234" to PassphrasePolicy.REASON_DIGITS_ONLY_PIN_FORBIDDEN,
      "987654" to PassphrasePolicy.REASON_DIGITS_ONLY_PIN_FORBIDDEN,
      "123456789012" to PassphrasePolicy.REASON_DIGITS_ONLY_PIN_FORBIDDEN,
      "shortPass1!" to PassphrasePolicy.REASON_TOO_SHORT,
      "            " to PassphrasePolicy.REASON_BLANK,
      "aaaaaaaaaaaa" to PassphrasePolicy.REASON_LOW_VARIETY,
    )

    for ((candidate, expectedReason) in rejectedCases) {
      var thrown: WeakPassphraseException? = null
      try {
        PassphrasePolicy.validate(candidate.toCharArray())
      } catch (e: WeakPassphraseException) {
        thrown = e
      }
      assertNotNull("Expected WeakPassphraseException for '$candidate'", thrown)
      assertEquals(expectedReason, thrown!!.reasonCode)
    }
  }

  @Test
  fun passphrasePolicy_rejectsExcessiveRepetitionAndSequentialRuns() {
    val weakCandidates = listOf(
      "aaaaaaaaabcd" to PassphrasePolicy.REASON_EXCESSIVE_REPETITION,
      "aaaaaaa!@#12" to PassphrasePolicy.REASON_EXCESSIVE_REPETITION,
      "abcdefghijkl" to PassphrasePolicy.REASON_SEQUENTIAL_CHARS,
      "zyxwvutsrqpo" to PassphrasePolicy.REASON_SEQUENTIAL_CHARS,
      "123456789012" to PassphrasePolicy.REASON_DIGITS_ONLY_PIN_FORBIDDEN,
      "vault!123999" to PassphrasePolicy.REASON_SEQUENTIAL_CHARS,
      "vault!987444" to PassphrasePolicy.REASON_SEQUENTIAL_CHARS,
      "Vault!AbC999" to PassphrasePolicy.REASON_SEQUENTIAL_CHARS,
    )

    for ((candidate, expectedReason) in weakCandidates) {
      var thrown: WeakPassphraseException? = null
      try {
        PassphrasePolicy.validate(candidate.toCharArray())
      } catch (e: WeakPassphraseException) {
        thrown = e
      }
      assertNotNull("Expected WeakPassphraseException for '$candidate'", thrown)
      assertEquals("Unexpected reasonCode for '$candidate'", expectedReason, thrown!!.reasonCode)
    }
  }

  @Test
  fun passphrasePolicy_acceptsValidPassphrasesAtBoundaryAndDoesNotBlockLegacyUnlock() {
    // Exactly half of length (6 'a' out of 12) with no 3-char sequence is allowed.
    PassphrasePolicy.validate("a!a@a#a\$a%a^".toCharArray())
    // Strong multi-word passphrase with 2-char adjacent pairs (e.g. "rs", "st") is allowed.
    PassphrasePolicy.validate("correct-horse-battery-staple-2026".toCharArray())

    // Existing vault created with an older low-entropy passphrase must still unwrap/unlock.
    val legacyPassphrase = "aaaaaaaaabcd"
    val masterDek = ByteArray(VaultCryptoConstants.MASTER_DEK_BYTES).also { SecureRandom().nextBytes(it) }
    val salt = ByteArray(PassphraseKeyWrapper.SALT_BYTES).also { SecureRandom().nextBytes(it) }
    val iv = ByteArray(VaultCryptoConstants.GCM_IV_BYTES).also { SecureRandom().nextBytes(it) }
    val iterations = 20_000

    val factory = javax.crypto.SecretKeyFactory.getInstance(PassphraseKeyWrapper.KDF_ALGORITHM)
    val keySpec = javax.crypto.spec.PBEKeySpec(
      legacyPassphrase.toCharArray(),
      salt,
      iterations,
      VaultCryptoConstants.AES_KEY_BITS,
    )
    val derived = factory.generateSecret(keySpec).encoded
    keySpec.clearPassword()
    val cipher = javax.crypto.Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION)
    cipher.init(
      javax.crypto.Cipher.ENCRYPT_MODE,
      javax.crypto.spec.SecretKeySpec(derived, "AES"),
      javax.crypto.spec.GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv),
    )
    cipher.updateAAD("the_perfect_vault_dek_v1|passphrase".toByteArray(Charsets.UTF_8))
    val legacyWrapped = PassphraseWrappedDek(
      salt = salt,
      iv = iv,
      ciphertextWithTag = cipher.doFinal(masterDek),
      iterations = iterations,
      kdfAlgorithm = PassphraseKeyWrapper.KDF_ALGORITHM,
    )

    val wrapper = PassphraseKeyWrapper(iterations = iterations)
    val unlockedDek = wrapper.unwrapDek(legacyPassphrase.toCharArray(), legacyWrapped)
    assertArrayEquals(masterDek, unlockedDek)
  }

  @Test
  fun passphraseWrapper_roundTripsDekWipesPassphraseBufferAndRejectsWrongOrTamperedInput() {
    assertTrue(
      "Production PBKDF2 default must be >= 600,000 iterations",
      PassphraseKeyWrapper.DEFAULT_ITERATIONS >= 600_000,
    )

    // Use a fast deterministic test iteration count >= MIN_ITERATIONS_FLOOR while keeping the
    // production default assertion above strictly enforced.
    val wrapper = PassphraseKeyWrapper(iterations = 20_000)
    val masterDek = ByteArray(VaultCryptoConstants.MASTER_DEK_BYTES).also { SecureRandom().nextBytes(it) }

    val wrapPassphrase = "correct-horse-battery-staple-2026".toCharArray()
    val wrapped = wrapper.wrapDek(wrapPassphrase, masterDek)
    assertTrue("Caller passphrase CharArray must be zeroed after wrapDek", wrapPassphrase.all { it == '\u0000' })
    assertEquals(PassphraseKeyWrapper.KDF_ALGORITHM, wrapped.kdfAlgorithm)
    assertEquals(20_000, wrapped.iterations)

    // Correct passphrase unwraps identically and wipes buffer.
    val unwrapPassphrase = "correct-horse-battery-staple-2026".toCharArray()
    val unwrapped = wrapper.unwrapDek(unwrapPassphrase, wrapped)
    assertTrue("Caller passphrase CharArray must be zeroed after unwrapDek", unwrapPassphrase.all { it == '\u0000' })
    assertArrayEquals(masterDek, unwrapped)

    // Wrong passphrase fails with VaultPassphraseMismatchException.
    val wrongPassphrase = "wrong-horse-battery-staple-2026".toCharArray()
    var mismatch: VaultPassphraseMismatchException? = null
    try {
      wrapper.unwrapDek(wrongPassphrase, wrapped)
    } catch (e: VaultPassphraseMismatchException) {
      mismatch = e
    }
    assertNotNull("Wrong passphrase must fail AEAD unwrap", mismatch)
    assertTrue("Wrong passphrase buffer must still be zeroed", wrongPassphrase.all { it == '\u0000' })

    // Tampered ciphertext fails AEAD authentication.
    val tamperedCt = wrapped.ciphertextWithTag.copyOf().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
    var tamperedMismatch: VaultPassphraseMismatchException? = null
    try {
      wrapper.unwrapDek("correct-horse-battery-staple-2026".toCharArray(), wrapped.copy(ciphertextWithTag = tamperedCt))
    } catch (e: VaultPassphraseMismatchException) {
      tamperedMismatch = e
    }
    assertNotNull("Tampered ciphertext must fail AEAD authentication", tamperedMismatch)

    // Tampered algorithm/iterations fails with VaultTamperException.
    var tamperEx: VaultTamperException? = null
    try {
      wrapper.unwrapDek(
        "correct-horse-battery-staple-2026".toCharArray(),
        wrapped.copy(kdfAlgorithm = "PBKDF2WithHmacSHA1"),
      )
    } catch (e: VaultTamperException) {
      tamperEx = e
    }
    assertNotNull("Unsupported KDF algorithm must be rejected", tamperEx)
  }
}
