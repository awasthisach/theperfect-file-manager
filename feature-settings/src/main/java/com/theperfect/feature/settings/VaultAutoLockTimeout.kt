package com.theperfect.feature.settings

/**
 * Allowed Vault inactivity auto-lock timeouts (Item B4).
 * Default is [FIVE_MINUTES] (`assistant default`), matching `VaultSessionController.DEFAULT_IDLE_TIMEOUT_MS`.
 */
enum class VaultAutoLockTimeout(
  val minutes: Int,
) {
  ONE_MINUTE(1),
  FIVE_MINUTES(5),
  FIFTEEN_MINUTES(15),
  THIRTY_MINUTES(30);

  fun toMillis(): Long = minutes.toLong() * 60L * 1000L

  companion object {
    val DEFAULT: VaultAutoLockTimeout = FIVE_MINUTES

    fun fromMinutesOrDefault(minutes: Int?): VaultAutoLockTimeout =
      entries.firstOrNull { it.minutes == minutes } ?: DEFAULT
  }
}
