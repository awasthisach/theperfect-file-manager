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
    val iterations = PassphraseKeyWrapper.DEFAULT_ITERATIONS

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

    val wrapper = PassphraseKeyWrapper(iterations = PassphraseKeyWrapper.DEFAULT_ITERATIONS)
    val masterDek = ByteArray(VaultCryptoConstants.MASTER_DEK_BYTES).also { SecureRandom().nextBytes(it) }

    val wrapPassphrase = "correct-horse-battery-staple-2026".toCharArray()
    val wrapped = wrapper.wrapDek(wrapPassphrase, masterDek)
    assertTrue("Caller passphrase CharArray must be zeroed after wrapDek", wrapPassphrase.all { it == '\u0000' })
    assertEquals(PassphraseKeyWrapper.KDF_ALGORITHM, wrapped.kdfAlgorithm)
    assertEquals(PassphraseKeyWrapper.DEFAULT_ITERATIONS, wrapped.iterations)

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

    // Downgraded iteration counts below 600,000 must be rejected with VaultTamperException.
    var downgradeEx: VaultTamperException? = null
    try {
      wrapper.unwrapDek(
        "correct-horse-battery-staple-2026".toCharArray(),
        wrapped.copy(iterations = 10_000),
      )
    } catch (e: VaultTamperException) {
      downgradeEx = e
    }
    assertNotNull("Downgraded PBKDF2 iteration count must be rejected", downgradeEx)
  }

  @Test
  fun passphraseWrapper_constructorEnforcesLowerAndUpperIterationBounds() {
    assertEquals(600_000, PassphraseKeyWrapper.MIN_ITERATIONS_FLOOR)
    assertEquals(1_200_000, PassphraseKeyWrapper.MAX_ITERATIONS_CEILING)
    // Supported boundary endpoints must be accepted.
    PassphraseKeyWrapper(iterations = PassphraseKeyWrapper.MIN_ITERATIONS_FLOOR)
    PassphraseKeyWrapper(iterations = PassphraseKeyWrapper.MAX_ITERATIONS_CEILING)

    val rejectedCounts = listOf(0, -1, -600_000, 10_000, 599_999, 1_200_001, Int.MAX_VALUE)
    for (count in rejectedCounts) {
      var thrown: IllegalArgumentException? = null
      try {
        PassphraseKeyWrapper(iterations = count)
      } catch (e: IllegalArgumentException) {
        thrown = e
      }
      assertNotNull("Expected IllegalArgumentException for constructor iterations=$count", thrown)
    }
  }

  @Test
  fun passphraseWrapper_acceptsSupportedMaxBoundAndRoundTripsDek() {
    val maxWrapper = PassphraseKeyWrapper(iterations = PassphraseKeyWrapper.MAX_ITERATIONS_CEILING)
    val masterDek = ByteArray(VaultCryptoConstants.MASTER_DEK_BYTES).also { SecureRandom().nextBytes(it) }
    val wrapped = maxWrapper.wrapDek("max-bound-passphrase-2026!".toCharArray(), masterDek)
    assertEquals(PassphraseKeyWrapper.MAX_ITERATIONS_CEILING, wrapped.iterations)

    val unwrapPassphrase = "max-bound-passphrase-2026!".toCharArray()
    val unwrapped = maxWrapper.unwrapDek(unwrapPassphrase, wrapped)
    assertArrayEquals(masterDek, unwrapped)
    assertTrue("Caller passphrase buffer must be wiped", unwrapPassphrase.all { it == '\u0000' })
  }

  @Test
  fun passphraseWrapper_rejectsOutOfRangeIterationsAndWipesPassphrase() {
    val wrapper = PassphraseKeyWrapper()
    val masterDek = ByteArray(VaultCryptoConstants.MASTER_DEK_BYTES).also { SecureRandom().nextBytes(it) }
    val wrapped = wrapper.wrapDek("bounds-check-passphrase-2026!".toCharArray(), masterDek)

    val rejectedCounts = listOf(0, -1, -600_000, 10_000, 599_999, 1_200_001, Int.MAX_VALUE)
    for (count in rejectedCounts) {
      val pass = "bounds-check-passphrase-2026!".toCharArray()
      val startNanos = System.nanoTime()
      var thrown: VaultTamperException? = null
      try {
        wrapper.unwrapDek(pass, wrapped.copy(iterations = count))
      } catch (e: VaultTamperException) {
        thrown = e
      }
      val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
      assertNotNull("Expected VaultTamperException for iterations=$count", thrown)
      assertTrue("Rejection for iterations=$count must happen before PBKDF2 (took ${elapsedMs}ms)", elapsedMs < 500L)
      assertTrue("Passphrase buffer must be wiped when rejecting iterations=$count", pass.all { it == '\u0000' })
    }
  }
}
