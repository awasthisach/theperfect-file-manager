package com.theperfect.core.security

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultBlobCipherDocumentationPolicyTest {

  @Test
  fun streamingDesignDocumentsImplementedBehaviorAndCurrentEvidence() {
    val candidates = listOf(
      File("../docs/VAULT_STREAMING_DESIGN.md"),
      File("docs/VAULT_STREAMING_DESIGN.md"),
    )
    val designFile = candidates.firstOrNull { it.isFile }
    assertNotNull("Vault streaming design document must be present", designFile)
    val design = designFile!!.readText(Charsets.UTF_8)

    assertTrue(
      "The document must identify the streaming implementation as implemented.",
      design.contains("IMPLEMENTED", ignoreCase = true),
    )
    assertTrue(
      "The document must record the 2 MiB in-memory preview guard.",
      design.contains("MAX_PREVIEW_BLOB_BYTES") && design.contains("2 MiB"),
    )
    assertTrue(
      "The document must describe the committed 12 MiB streaming test evidence.",
      design.contains("12 MiB"),
    )
    assertTrue(
      "The document must explicitly mark the 50 MiB benchmark as not run.",
      design.contains("50 MiB or larger heap/RSS benchmark: **NOT RUN**"),
    )
    assertFalse(
      "The document must not describe the current implementation as lacking encryptFile.",
      design.contains("currently has **no streaming `encryptFile(...)` method**"),
    )
    assertFalse(
      "The implemented architecture must not still be labelled as proposed.",
      design.contains("## 2. Proposed Streaming Architecture"),
    )
  }
}
