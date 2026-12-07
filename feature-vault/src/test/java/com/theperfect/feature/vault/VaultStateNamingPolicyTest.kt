package com.theperfect.feature.vault

import com.theperfect.core.model.security.VaultState
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static policy test ensuring elapsed-realtime fields on [VaultState.Unlocked] do not
 * carry misleading `*EpochMs` names (Item 17).
 */
class VaultStateNamingPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val marker = "core-model/src/main/java/com/theperfect/core/model/security/VaultSecurityModels.kt"
    return if (File(cwd, marker).exists()) cwd else cwd.parentFile
  }

  @Test
  fun staticCheck_vaultStateUnlockedAndController_haveNoEpochMsFields() {
    val root = repoRoot()
    val modelsFile = File(
      root,
      "core-model/src/main/java/com/theperfect/core/model/security/VaultSecurityModels.kt",
    )
    val controllerFile = File(
      root,
      "feature-vault/src/main/java/com/theperfect/feature/vault/VaultSessionController.kt",
    )
    assertTrue("VaultSecurityModels.kt must exist", modelsFile.exists())
    assertTrue("VaultSessionController.kt must exist", controllerFile.exists())

    val modelsSource = modelsFile.readText()
    val unlockedBlockRegex = Regex(
      """data\s+class\s+Unlocked\s*\((.*?)\)\s*:\s*VaultState""",
      setOf(RegexOption.DOT_MATCHES_ALL),
    )
    val unlockedMatch = unlockedBlockRegex.find(modelsSource)
    assertTrue("VaultState.Unlocked declaration must exist in VaultSecurityModels.kt", unlockedMatch != null)

    val unlockedParams = unlockedMatch!!.groupValues[1]
    val epochFieldRegex = Regex("""\b\w+EpochMs\b""")
    assertFalse(
      "VaultState.Unlocked must not declare *EpochMs fields for elapsed-realtime values; found in: $unlockedParams",
      epochFieldRegex.containsMatchIn(unlockedParams),
    )

    val declaredFieldNames = VaultState.Unlocked::class.java.declaredFields.map { it.name }
    assertTrue(
      "VaultState.Unlocked runtime fields must not end with EpochMs; found: $declaredFieldNames",
      declaredFieldNames.none { it.endsWith("EpochMs") },
    )

    val controllerSource = controllerFile.readText()
    assertFalse(
      "VaultSessionController.kt must not reference *EpochMs fields on VaultState.Unlocked",
      epochFieldRegex.containsMatchIn(controllerSource),
    )
  }
}
