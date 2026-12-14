package com.theperfect.feature.settings

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Properties

/**
 * App-private preference persistence contract for local settings (zero network calls).
 */
interface SettingsPreferenceStore {
  fun readAutoLockTimeout(): VaultAutoLockTimeout

  fun writeAutoLockTimeout(timeout: VaultAutoLockTimeout)
}

/**
 * File-backed app-private preferences store (`assistant default`).
 *
 * Persists settings to a private `.properties` file (placed under `noBackupFilesDir` in production)
 * using an atomic temp-file write + rename strategy. Missing or malformed entries fall back safely
 * to [VaultAutoLockTimeout.DEFAULT].
 */
class FileSettingsPreferenceStore(
  private val file: File,
) : SettingsPreferenceStore {
  private val ioLock = Any()

  override fun readAutoLockTimeout(): VaultAutoLockTimeout = synchronized(ioLock) {
    if (!file.isFile) return VaultAutoLockTimeout.DEFAULT
    val properties = Properties()
    val loaded = runCatching {
      FileInputStream(file).use { input ->
        properties.load(input)
      }
    }.isSuccess
    if (!loaded) return VaultAutoLockTimeout.DEFAULT
    val rawMinutes = properties.getProperty(KEY_VAULT_AUTO_LOCK_MINUTES)?.trim()?.toIntOrNull()
    VaultAutoLockTimeout.fromMinutesOrDefault(rawMinutes)
  }

  override fun writeAutoLockTimeout(timeout: VaultAutoLockTimeout) {
    synchronized(ioLock) {
      val parent = file.parentFile
      if (parent != null && !parent.exists()) {
        parent.mkdirs()
      }
      val properties = Properties()
      if (file.isFile) {
        runCatching {
          FileInputStream(file).use { input ->
            properties.load(input)
          }
        }
      }
      properties.setProperty(KEY_VAULT_AUTO_LOCK_MINUTES, timeout.minutes.toString())

      val tempFile = File(parent ?: file.absoluteFile.parentFile, "${file.name}.tmp")
      FileOutputStream(tempFile).use { output ->
        properties.store(output, "The Perfect app-private settings")
        output.fd.sync()
      }
      if (!tempFile.renameTo(file)) {
        if (file.exists() && !file.delete()) {
          tempFile.delete()
          throw IOException("Failed to replace settings preference file.")
        }
        if (!tempFile.renameTo(file)) {
          tempFile.delete()
          throw IOException("Failed to commit settings preference file.")
        }
      }
    }
  }

  companion object {
    const val KEY_VAULT_AUTO_LOCK_MINUTES: String = "vault_auto_lock_minutes"
  }
}
