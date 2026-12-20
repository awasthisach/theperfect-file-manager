package com.theperfect.core.security

import org.junit.Assert.assertArrayEquals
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
}
