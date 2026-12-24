package com.theperfect.core.security

import com.theperfect.core.model.security.VaultTamperException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultBackupKeyUnwrapperTest {
  private val wrapper = PassphraseKeyWrapper()
  private val masterDek = ByteArray(32) { (it + 1).toByte() }

  @Test
  fun correctPassphrase_returnsSameDatabaseKeyEveryTime() {
    val wrapped = wrapper.wrapDek("backup-pass-2026".toCharArray(), masterDek.copyOf())
    val unwrapper = VaultBackupKeyUnwrapper(wrapper)
    val first = unwrapper.unwrapDatabaseKey("backup-pass-2026".toCharArray(), wrapped)
    val second = unwrapper.unwrapDatabaseKey("backup-pass-2026".toCharArray(), wrapped)
    assertTrue(first.isNotEmpty())
    assertArrayEquals(first, second)
  }

  @Test(expected = VaultPassphraseMismatchException::class)
  fun wrongPassphrase_isRejected() {
    val wrapped = wrapper.wrapDek("backup-pass-2026".toCharArray(), masterDek.copyOf())
    VaultBackupKeyUnwrapper(wrapper).unwrapDatabaseKey("wrong-pass-2026".toCharArray(), wrapped)
  }

  @Test
  fun outOfRangeIterationCounts_areRejectedWithVaultTamperAndPassphraseIsWiped() {
    val wrapped = wrapper.wrapDek("backup-pass-2026".toCharArray(), masterDek.copyOf())
    val unwrapper = VaultBackupKeyUnwrapper(wrapper)

    for (count in listOf(0, -1, 599_999, 1_200_001, Int.MAX_VALUE)) {
      val pass = "backup-pass-2026".toCharArray()
      val startNanos = System.nanoTime()
      var thrown: VaultTamperException? = null
      try {
        unwrapper.unwrapKeys(pass, wrapped.copy(iterations = count))
      } catch (e: VaultTamperException) {
        thrown = e
      }
      val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
      assertNotNull("Expected VaultTamperException for backup iterations=$count", thrown)
      assertTrue("Rejection for iterations=$count must happen before PBKDF2 (took ${elapsedMs}ms)", elapsedMs < 500L)
      assertTrue("Passphrase buffer must be wiped for iterations=$count", pass.all { it == '\u0000' })
    }
  }
}
