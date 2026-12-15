package com.theperfectfilemanager

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import com.theperfect.feature.vault.BiometricAuthResult
import com.theperfect.feature.vault.BiometricAuthenticatorSelector
import com.theperfect.feature.vault.BiometricCapability
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for Item U2 AndroidBiometricAuthGateway mappings, API 26-29 vs 30+ authenticator
 * masks, FragmentActivity host migration, and module isolation boundaries.
 */
class AndroidBiometricAuthGatewayPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }

  @Test
  fun allowedAuthenticatorsMask_matchesApi30PlusAndApi26To29Policy() {
    val api29Mask = AndroidBiometricAuthGateway.allowedAuthenticatorsMask(
      BiometricAuthenticatorSelector.selectForApiLevel(29),
    )
    assertEquals(BiometricManager.Authenticators.BIOMETRIC_STRONG, api29Mask)

    val api26Mask = AndroidBiometricAuthGateway.allowedAuthenticatorsMask(
      BiometricAuthenticatorSelector.selectForApiLevel(26),
    )
    assertEquals(BiometricManager.Authenticators.BIOMETRIC_STRONG, api26Mask)

    val api30Mask = AndroidBiometricAuthGateway.allowedAuthenticatorsMask(
      BiometricAuthenticatorSelector.selectForApiLevel(30),
    )
    assertEquals(
      BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
      api30Mask,
    )

    val api36Mask = AndroidBiometricAuthGateway.allowedAuthenticatorsMask(
      BiometricAuthenticatorSelector.selectForApiLevel(36),
    )
    assertEquals(
      BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
      api36Mask,
    )
  }

  @Test
  fun mapBiometricErrorCode_mapsCancelAndLockoutsAccurately() {
    assertEquals(
      BiometricAuthResult.Cancelled,
      AndroidBiometricAuthGateway.mapBiometricErrorCode(BiometricPrompt.ERROR_USER_CANCELED),
    )
    assertEquals(
      BiometricAuthResult.Cancelled,
      AndroidBiometricAuthGateway.mapBiometricErrorCode(BiometricPrompt.ERROR_NEGATIVE_BUTTON),
    )
    assertEquals(
      BiometricAuthResult.Cancelled,
      AndroidBiometricAuthGateway.mapBiometricErrorCode(BiometricPrompt.ERROR_CANCELED),
    )
    assertEquals(
      BiometricAuthResult.HardwareLockout(permanent = false),
      AndroidBiometricAuthGateway.mapBiometricErrorCode(BiometricPrompt.ERROR_LOCKOUT),
    )
    assertEquals(
      BiometricAuthResult.HardwareLockout(permanent = true),
      AndroidBiometricAuthGateway.mapBiometricErrorCode(BiometricPrompt.ERROR_LOCKOUT_PERMANENT),
    )
    assertEquals(
      BiometricAuthResult.Unavailable(BiometricCapability.NONE_ENROLLED),
      AndroidBiometricAuthGateway.mapBiometricErrorCode(BiometricPrompt.ERROR_NO_BIOMETRICS),
    )
    assertEquals(
      BiometricAuthResult.Unavailable(BiometricCapability.NO_HARDWARE),
      AndroidBiometricAuthGateway.mapBiometricErrorCode(BiometricPrompt.ERROR_HW_NOT_PRESENT),
    )
  }

  @Test
  fun staticCheck_mainActivityExtendsFragmentActivity_andBiometricPromptIsIsolatedInApp() {
    assertTrue(
      "MainActivity must extend FragmentActivity for BiometricPrompt host support",
      FragmentActivity::class.java.isAssignableFrom(MainActivity::class.java),
    )

    val root = repoRoot()
    val nonAppModules = listOf("core-security", "feature-vault", "core-model")
    for (module in nonAppModules) {
      val mainSrc = File(root, "$module/src/main")
      val ktFiles = mainSrc.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
      for (file in ktFiles) {
        val text = file.readText()
        assertFalse(
          "$module must not import androidx.biometric directly (${file.name})",
          text.contains("androidx.biometric"),
        )
      }
    }
  }

  @Test
  fun staticCheck_noPassphraseRemovalPathExistsInVaultSecurityOrViewModel() {
    val root = repoRoot()
    val targets = listOf(
      File(root, "core-security/src/main/java/com/theperfect/core/security/VaultKeyManager.kt"),
      File(root, "feature-vault/src/main/java/com/theperfect/feature/vault/VaultSessionController.kt"),
      File(root, "feature-vault/src/main/java/com/theperfect/feature/vault/VaultUiViewModel.kt"),
    )
    val forbiddenMethodRegex = Regex("""\b(remove|delete|clear)Passphrase\w*""", RegexOption.IGNORE_CASE)
    for (file in targets) {
      val text = file.readText()
      assertFalse(
        "${file.name} must not provide any method to remove the mandatory recovery passphrase",
        forbiddenMethodRegex.containsMatchIn(text),
      )
    }
  }
}
