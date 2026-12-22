package com.theperfect.feature.vault

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Source policy guard: UI error boundaries must not convert JVM/VM fatal Errors
 * (for example OutOfMemoryError or LinkageError) into ordinary recoverable UI state.
 */
class VaultUiViewModelPolicyTest {

  @Test
  fun uiErrorBoundaries_doNotSwallowFatalErrors() {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val relative = "src/main/java/com/theperfect/feature/vault/VaultUiViewModel.kt"
    val sourceFile = if (File(cwd, relative).exists()) {
      File(cwd, relative)
    } else {
      File(cwd, "feature-vault/$relative")
    }
    val source = sourceFile.readText()

    assertFalse(
      "VaultUiViewModel must catch recoverable Exceptions, not silently swallow fatal Throwable Errors",
      Regex("""catch\\s*\\(\\s*_\\s*:\\s*Throwable\\s*\\)""").containsMatchIn(source),
    )
  }
}
