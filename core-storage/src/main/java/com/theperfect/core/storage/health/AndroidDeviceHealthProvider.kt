package com.theperfect.core.storage.health

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.theperfect.core.model.search.DeviceHealthProvider
import com.theperfect.core.model.search.DeviceIndexingConditions

/**
 * Android runtime implementation of [DeviceHealthProvider] (Phase S5).
 *
 * Reads sticky battery broadcast and PowerManager thermal status (API 29+) without requiring any
 * Android permissions or network access. Real device battery/thermal behavior remains NOT VERIFIED
 * until executed on physical Android hardware.
 */
class AndroidDeviceHealthProvider(
  private val appContext: Context,
) : DeviceHealthProvider {

  override fun currentConditions(): DeviceIndexingConditions {
    val batteryIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    val batteryPercent = if (level >= 0 && scale > 0) {
      ((level * 100) / scale).coerceIn(0, 100)
    } else {
      100
    }

    val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
      status == BatteryManager.BATTERY_STATUS_FULL

    val isThermalThrottled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
      val thermalStatus = powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
      thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
    } else {
      false
    }

    return DeviceIndexingConditions(
      batteryPercent = batteryPercent,
      isCharging = isCharging,
      isThermalThrottled = isThermalThrottled,
    )
  }
}
