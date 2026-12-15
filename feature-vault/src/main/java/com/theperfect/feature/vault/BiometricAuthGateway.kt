package com.theperfect.feature.vault

import javax.crypto.Cipher

enum class BiometricAuthPurpose {
  ENROLL_VAULT_KEY,
  UNLOCK_VAULT,
}

enum class BiometricCapability {
  AVAILABLE,
  NONE_ENROLLED,
  NO_HARDWARE,
  HARDWARE_UNAVAILABLE,
  SECURITY_UPDATE_REQUIRED,
  UNSUPPORTED,
}

/**
 * Pure-Kotlin authenticator selection policy for Android BiometricPrompt (OD-05):
 * - API 30+: BIOMETRIC_STRONG | DEVICE_CREDENTIAL with CryptoObject (no negative button allowed).
 * - API 26-29: BIOMETRIC_STRONG only with CryptoObject plus a recovery-passphrase negative button
 *   (Android API < 30 forbids combining DEVICE_CREDENTIAL with CryptoObject; when no strong
 *   biometric is enrolled on API 26-29, recovery passphrase is used directly).
 */
data class BiometricAuthenticatorPolicy(
  val allowBiometricStrong: Boolean,
  val allowDeviceCredential: Boolean,
  val requiresNegativeButton: Boolean,
  val usesCryptoObject: Boolean = true,
)

object BiometricAuthenticatorSelector {
  const val API_LEVEL_BIOMETRIC_WITH_DEVICE_CREDENTIAL_CRYPTO: Int = 30

  fun selectForApiLevel(sdkInt: Int): BiometricAuthenticatorPolicy =
    if (sdkInt >= API_LEVEL_BIOMETRIC_WITH_DEVICE_CREDENTIAL_CRYPTO) {
      BiometricAuthenticatorPolicy(
        allowBiometricStrong = true,
        allowDeviceCredential = true,
        requiresNegativeButton = false,
        usesCryptoObject = true,
      )
    } else {
      BiometricAuthenticatorPolicy(
        allowBiometricStrong = true,
        allowDeviceCredential = false,
        requiresNegativeButton = true,
        usesCryptoObject = true,
      )
    }
}

data class BiometricAuthRequest(
  val purpose: BiometricAuthPurpose,
  val cipher: Cipher,
)

sealed interface BiometricAuthResult {
  data class Success(
    val authenticatedCipher: Cipher,
  ) : BiometricAuthResult

  data object Cancelled : BiometricAuthResult

  data class HardwareLockout(
    val permanent: Boolean,
  ) : BiometricAuthResult

  data object KeyInvalidated : BiometricAuthResult

  data class Unavailable(
    val capability: BiometricCapability,
  ) : BiometricAuthResult

  data class Error(
    val errorCode: Int,
  ) : BiometricAuthResult
}

/**
 * Platform-neutral biometric authentication bridge so vault unlock and Keystore enrollment
 * logic run deterministically in JVM unit tests with fakes while Android BiometricPrompt
 * remains strictly isolated inside :app.
 */
interface BiometricAuthGateway {
  fun checkCapability(): BiometricCapability

  suspend fun authenticate(request: BiometricAuthRequest): BiometricAuthResult
}
