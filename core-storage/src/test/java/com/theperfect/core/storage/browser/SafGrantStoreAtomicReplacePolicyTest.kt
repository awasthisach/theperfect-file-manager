package com.theperfect.core.storage.browser

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards against deleting the previous persisted grant store before replacement succeeds. */
class SafGrantStoreAtomicReplacePolicyTest {

  @Test
  fun grantStore_replacementDoesNotDeletePreviousFileBeforeCommit() {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val relative = "src/main/java/com/theperfect/core/storage/browser/FileSafTreeGrantStore.kt"
    val sourceFile = if (File(cwd, relative).exists()) File(cwd, relative)
      else File(cwd, "core-storage/$relative")
    val source = sourceFile.readText()

    assertTrue(
      "SAF grant store must replace using NIO move with REPLACE_EXISTING",
      source.contains("StandardCopyOption.REPLACE_EXISTING"),
    )
    assertFalse(
      "SAF grant store must never delete the old persisted file before replacement",
      Regex("""file\\.delete\\s*\\(""").containsMatchIn(source),
    )
  }
}
