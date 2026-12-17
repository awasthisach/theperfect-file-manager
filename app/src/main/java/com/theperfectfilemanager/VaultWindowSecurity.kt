package com.theperfectfilemanager

import com.theperfect.core.model.security.VaultState
import com.theperfect.feature.browser.BrowserUiViewModel
import com.theperfect.feature.vault.VaultUiState

/**
 * Pure policy deciding whether the host window must have `WindowManager.LayoutParams.FLAG_SECURE`
 * enabled to block screenshots, screen recording, and Android Recents thumbnails.
 *
 * Security invariants:
 * - The Vault destination is ALWAYS protected (even while locked/uninitialized, to protect
 *   passphrase entry, lockout screens, and decrypted content/previews).
 * - The Browser destination is protected whenever the Vault is unlocked OR [BrowserUiState]
 *   still holds any unlocked Vault items (prevents exposure of `UnlockedVaultSectionCard`
 *   during navigation transitions or lock teardown).
 */
internal fun shouldApplyWindowFlagSecure(
  currentRoute: String?,
  isVaultUnlocked: Boolean,
  hasBrowserUnlockedVaultItems: Boolean,
): Boolean =
  currentRoute == AppShellRoutes.VAULT ||
    (currentRoute == AppShellRoutes.BROWSER && (isVaultUnlocked || hasBrowserUnlockedVaultItems))

/**
 * Applies or clears `FLAG_SECURE` via the provided window callbacks.
 */
internal fun applyWindowFlagSecure(
  shouldSecure: Boolean,
  addSecureFlag: () -> Unit,
  clearSecureFlag: () -> Unit,
) {
  if (shouldSecure) {
    addSecureFlag()
  } else {
    clearSecureFlag()
  }
}

/**
 * Synchronizes Browser Vault visibility against BOTH the authoritative domain [controllerState]
 * and [vaultUiState].
 *
 * Security invariant: As soon as either [controllerState] or [vaultUiState.vaultState] is not
 * [VaultState.Unlocked], Browser unlocked Vault items are cleared unconditionally.
 */
internal fun syncBrowserVaultVisibility(
  browserViewModel: BrowserUiViewModel,
  controllerState: VaultState,
  vaultUiState: VaultUiState,
) {
  val isUnlocked = controllerState is VaultState.Unlocked &&
    vaultUiState.vaultState is VaultState.Unlocked
  browserViewModel.updateVaultVisibility(
    isUnlocked = isUnlocked,
    items = if (isUnlocked) vaultUiState.items else emptyList(),
  )
}
