/* Copyright (c) 2026 SiBelajar Tech. All rights reserved. */
package com.sibelajar.safebrowser.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import androidx.core.content.ContextCompat

/**
 * Receiver baterai untuk mencegah false-positive pelanggaran WINDOW_BLUR saat dialog
 * sistem baterai lemah muncul di HP siswa (grace window 10 detik) serta indikator baterai rendah.
 */
class BatteryStateReceiver(
    private val listener: Listener
) : BroadcastReceiver() {

    interface Listener {
        fun onBatteryStatusUpdated(levelPercent: Int, isLowBattery: Boolean, isCharging: Boolean)
        fun onBatteryLowGraceActivated(graceDurationMs: Long)
    }

    companion object {
        const val BATTERY_GRACE_WINDOW_MS = 10_000L
        const val LOW_BATTERY_THRESHOLD_PERCENT = 15

        fun createIntentFilter(): IntentFilter {
            return IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_LOW)
                addAction(Intent.ACTION_BATTERY_CHANGED)
            }
        }
    }

    @Volatile
    private var batteryGraceUntilElapsedMs: Long = 0L

    private var wasLowBattery: Boolean = false
    private var isRegistered: Boolean = false

    /**
     * Mengembalikan true jika perangkat sedang berada dalam masa toleransi 10 detik
     * pasca peringatan baterai lemah sistem Android.
     */
    fun isInBatteryGraceWindow(): Boolean {
        return SystemClock.elapsedRealtime() < batteryGraceUntilElapsedMs
    }

    /**
     * Mendaftarkan receiver secara aman (kompatibel Android 8 hingga Android 14+ RECEIVER_NOT_EXPORTED).
     */
    fun register(context: Context) {
        if (isRegistered) return
        try {
            ContextCompat.registerReceiver(
                context,
                this,
                createIntentFilter(),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isRegistered = true
        } catch (_: Throwable) {
            isRegistered = false
        }
    }

    /**
     * Melepas receiver secara aman tanpa crash jika sudah tidak terdaftar.
     */
    fun unregister(context: Context) {
        if (!isRegistered) return
        try {
            context.unregisterReceiver(this)
        } catch (_: IllegalArgumentException) {
            // Abaikan jika receiver sudah dilepas sistem
        } finally {
            isRegistered = false
        }
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BATTERY_LOW -> {
                activateBatteryGraceWindow()
                listener.onBatteryStatusUpdated(
                    levelPercent = LOW_BATTERY_THRESHOLD_PERCENT,
                    isLowBattery = true,
                    isCharging = false
                )
            }

            Intent.ACTION_BATTERY_CHANGED -> {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)

                val percent = if (level >= 0 && scale > 0) {
                    (level * 100) / scale
                } else {
                    100
                }

                val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                val isLow = percent <= LOW_BATTERY_THRESHOLD_PERCENT && !isCharging

                if (isLow && !wasLowBattery) {
                    activateBatteryGraceWindow()
                }
                wasLowBattery = isLow

                listener.onBatteryStatusUpdated(
                    levelPercent = percent,
                    isLowBattery = isLow,
                    isCharging = isCharging
                )
            }
        }
    }

    private fun activateBatteryGraceWindow() {
        batteryGraceUntilElapsedMs = SystemClock.elapsedRealtime() + BATTERY_GRACE_WINDOW_MS
        listener.onBatteryLowGraceActivated(BATTERY_GRACE_WINDOW_MS)
    }
}
