package com.theperfect.core.data.repository

import android.util.Log

internal fun interface UnknownEnumWarningSink {
  fun warn(message: String)
}

internal object AndroidLogUnknownEnumWarningSink : UnknownEnumWarningSink {
  private const val LOG_TAG = "PerfectEnumDecode"

  override fun warn(message: String) {
    try {
      Log.w(LOG_TAG, message)
    } catch (_: RuntimeException) {
      // Plain JVM unit tests use unmocked android.jar Log stubs.
    }
  }
}

internal object UnknownEnumFallback {
  @Volatile
  var warningSink: UnknownEnumWarningSink = AndroidLogUnknownEnumWarningSink

  fun formatWarning(enumName: String, field: String): String =
    "Unknown persisted $enumName value in field '$field'; using fallback."
}

internal inline fun <reified E : Enum<E>> decodeEnumOrNull(
  raw: String,
  field: String,
  normalize: (String) -> String = { it },
  warningSink: UnknownEnumWarningSink = UnknownEnumFallback.warningSink,
): E? {
  val candidate = normalize(raw)
  val matched = enumValues<E>().firstOrNull { it.name == candidate }
  if (matched == null) {
    warningSink.warn(
      UnknownEnumFallback.formatWarning(
        enumName = E::class.java.simpleName,
        field = field,
      ),
    )
  }
  return matched
}

internal inline fun <reified E : Enum<E>> decodeEnumOrDefault(
  raw: String,
  default: E,
  field: String,
  normalize: (String) -> String = { it },
  warningSink: UnknownEnumWarningSink = UnknownEnumFallback.warningSink,
): E = decodeEnumOrNull<E>(
  raw = raw,
  field = field,
  normalize = normalize,
  warningSink = warningSink,
) ?: default
