package com.theperfectfilemanager

import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.theperfect.feature.vault.BiometricAuthGateway
import com.theperfect.feature.vault.BiometricAuthPurpose
import com.theperfect.feature.vault.BiometricAuthRequest
import com.theperfect.feature.vault.BiometricAuthResult
import com.theperfect.feature.vault.BiometricAuthenticatorPolicy
import com.theperfect.feature.vault.BiometricAuthenticatorSelector
import com.theperfect.feature.vault.BiometricCapability
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Android BiometricPrompt implementation of [BiometricAuthGateway], strictly isolated in :app.
 *
 * - Uses [BiometricAuthenticatorSelector] to bind `BIOMETRIC_STRONG | DEVICE_CREDENTIAL` with
 *   `CryptoObject` on API 30+, and `BIOMETRIC_STRONG` with `CryptoObject` plus a recovery
 *   passphrase negative button on API 26-29.
 * - Never creates a standalone app-PIN, never logs credentials or error text, and never makes
 *   network calls.
 */
class AndroidBiometricAuthGateway(
  private val activity: FragmentActivity,
  private val sdkInt: Int = Build.VERSION.SDK_INT,
) : BiometricAuthGateway {

  override fun checkCapability(): BiometricCapability {
    val policy = BiometricAuthenticatorSelector.selectForApiLevel(sdkInt)
    val allowedAuthenticators = allowedAuthenticatorsMask(policy)
    val status = BiometricManager.from(activity).canAuthenticate(allowedAuthenticators)
    return mapBiometricManagerStatus(status)
  }

  override suspend fun authenticate(request: BiometricAuthRequest): BiometricAuthResult {
    val capability = checkCapability()
    if (capability != BiometricCapability.AVAILABLE) {
      return BiometricAuthResult.Unavailable(capability)
    }

    val policy = BiometricAuthenticatorSelector.selectForApiLevel(sdkInt)
    val promptInfo = buildPromptInfo(request.purpose, policy)

    return suspendCancellableCoroutine { continuation ->
      val completed = AtomicBoolean(false)

      fun finish(result: BiometricAuthResult) {
        if (completed.compareAndSet(false, true) && continuation.isActive) {
          continuation.resume(result)
        }
      }

      val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
          val authenticatedCipher = result.cryptoObject?.cipher
          if (authenticatedCipher != null) {
            finish(BiometricAuthResult.Success(authenticatedCipher))
          } else {
            finish(BiometricAuthResult.Error(ERROR_MISSING_CRYPTO_OBJECT))
          }
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
          finish(mapBiometricErrorCode(errorCode))
        }

        override fun onAuthenticationFailed() {
          // Intentionally keep the system prompt open; OS tracks biometric retry attempts
          // and delivers ERROR_LOCKOUT / ERROR_LOCKOUT_PERMANENT if exceeded.
        }
      }

      activity.runOnUiThread {
        if (completed.get() || !continuation.isActive) return@runOnUiThread
        val prompt = BiometricPrompt(
          activity,
          ContextCompat.getMainExecutor(activity),
          callback,
        )
        continuation.invokeOnCancellation {
          if (completed.compareAndSet(false, true)) {
            activity.runOnUiThread {
              try { prompt.cancelAuthentication() } catch (_: Exception) {
                  // Prompt already dismissed; nothing to cancel.
                }
            }
          }
        }
        try {
          prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(request.cipher))
        } catch (_: Exception) {
          finish(BiometricAuthResult.Error(ERROR_PROMPT_LAUNCH_FAILED))
        }
      }
    }
  }

  private fun buildPromptInfo(
    purpose: BiometricAuthPurpose,
    policy: BiometricAuthenticatorPolicy,
  ): BiometricPrompt.PromptInfo {
    val (titleRes, subtitleRes) = when (purpose) {
      BiometricAuthPurpose.ENROLL_VAULT_KEY ->
        R.string.vault_biometric_enroll_title to R.string.vault_biometric_enroll_subtitle
      BiometricAuthPurpose.UNLOCK_VAULT ->
        R.string.vault_biometric_unlock_title to R.string.vault_biometric_unlock_subtitle
    }
    val builder = BiometricPrompt.PromptInfo.Builder()
      .setTitle(activity.getString(titleRes))
      .setSubtitle(activity.getString(subtitleRes))
      .setAllowedAuthenticators(allowedAuthenticatorsMask(policy))

    if (policy.requiresNegativeButton) {
      builder.setNegativeButtonText(
        activity.getString(R.string.vault_biometric_negative_use_passphrase),
      )
    }

    return builder.build()
  }

  companion object {
    internal const val ERROR_MISSING_CRYPTO_OBJECT: Int = -1
    internal const val ERROR_PROMPT_LAUNCH_FAILED: Int = -2

    internal fun allowedAuthenticatorsMask(policy: BiometricAuthenticatorPolicy): Int {
      var mask = 0
      if (policy.allowBiometricStrong) {
        mask = mask or BiometricManager.Authenticators.BIOMETRIC_STRONG
      }
      if (policy.allowDeviceCredential) {
        mask = mask or BiometricManager.Authenticators.DEVICE_CREDENTIAL
      }
      return mask
    }

    internal fun mapBiometricManagerStatus(status: Int): BiometricCapability = when (status) {
      BiometricManager.BIOMETRIC_SUCCESS -> BiometricCapability.AVAILABLE
      BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricCapability.NONE_ENROLLED
      BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> BiometricCapability.NO_HARDWARE
      BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> BiometricCapability.HARDWARE_UNAVAILABLE
      BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> BiometricCapability.SECURITY_UPDATE_REQUIRED
      else -> BiometricCapability.UNSUPPORTED
    }

    internal fun mapBiometricErrorCode(errorCode: Int): BiometricAuthResult = when (errorCode) {
      BiometricPrompt.ERROR_USER_CANCELED,
      BiometricPrompt.ERROR_NEGATIVE_BUTTON,
      BiometricPrompt.ERROR_CANCELED,
      -> BiometricAuthResult.Cancelled

      BiometricPrompt.ERROR_LOCKOUT -> BiometricAuthResult.HardwareLockout(permanent = false)
      BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> BiometricAuthResult.HardwareLockout(permanent = true)

      BiometricPrompt.ERROR_NO_BIOMETRICS,
      BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
      -> BiometricAuthResult.Unavailable(BiometricCapability.NONE_ENROLLED)

      BiometricPrompt.ERROR_HW_NOT_PRESENT -> BiometricAuthResult.Unavailable(BiometricCapability.NO_HARDWARE)
      BiometricPrompt.ERROR_HW_UNAVAILABLE -> BiometricAuthResult.Unavailable(BiometricCapability.HARDWARE_UNAVAILABLE)
      BiometricPrompt.ERROR_SECURITY_UPDATE_REQUIRED ->
        BiometricAuthResult.Unavailable(BiometricCapability.SECURITY_UPDATE_REQUIRED)

      else -> BiometricAuthResult.Error(errorCode)
    }
  }
}
