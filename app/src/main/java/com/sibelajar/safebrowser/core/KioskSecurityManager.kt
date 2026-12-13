/* Copyright (c) 2026 SiBelajar Tech. All rights reserved. */
package com.sibelajar.safebrowser.core

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.view.Window
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Pengelola keamanan kiosk hardware untuk perangkat pribadi siswa (BYOD)
 * tanpa memerlukan hak Device Owner, Root, atau Accessibility Service.
 */
object KioskSecurityManager {

    /**
     * Mengaktifkan perlindungan jendela ujian:
     * - Anti-sleep tanpa izin WAKE_LOCK (FLAG_KEEP_SCREEN_ON)
     * - Anti-screenshot & anti-screen-recording (FLAG_SECURE)
     * - Anti-floating-window / overlay pada Android 12+ (API 31+)
     */
    fun applyWindowSecurityFlags(window: Window) {
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SECURE
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val attributes = window.attributes
            attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = attributes
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                window.setHideOverlayWindows(true)
            } catch (_: SecurityException) {
                // Fallback aman jika OEM membatasi HIDE_OVERLAY_WINDOWS pada profil tertentu
            } catch (_: Throwable) {
                // Cegah crash pada ROM modifikasi non-standar
            }
        }
    }

    /**
     * Melepas flag jendela keamanan saat sesi ujian selesai dengan aman.
     */
    fun clearWindowSecurityFlags(window: Window) {
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SECURE
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                window.setHideOverlayWindows(false)
            } catch (_: Throwable) {
                // Abaikan dengan aman saat pembersihan
            }
        }
    }

    /**
     * Mengaktifkan mode layar penuh imersif berbasis AndroidX WindowInsetsControllerCompat.
     * Bilah sistem hanya muncul sementara saat diusap dari tepi layar.
     */
    fun enableImmersiveMode(window: Window) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    /**
     * Mengembalikan bilah navigasi & status sistem secara normal.
     */
    fun disableImmersiveMode(window: Window) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.show(WindowInsetsCompat.Type.systemBars())
    }

    /**
     * Membaca status Lock Task Mode saat ini dari ActivityManager.
     */
    fun getLockTaskModeState(activity: Activity): Int {
        val activityManager =
            activity.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return ActivityManager.LOCK_TASK_MODE_NONE
        return try {
            activityManager.lockTaskModeState
        } catch (_: Throwable) {
            ActivityManager.LOCK_TASK_MODE_NONE
        }
    }

    /**
     * Mendeteksi apakah aplikasi masih dalam kondisi Screen Pinning / Lock Task aktif.
     * Digunakan untuk mendeteksi bila siswa melepas pin secara manual di tengah ujian.
     */
    fun isKioskPinned(activity: Activity): Boolean {
        val state = getLockTaskModeState(activity)
        return state == ActivityManager.LOCK_TASK_MODE_PINNED ||
            state == ActivityManager.LOCK_TASK_MODE_LOCKED
    }

    /**
     * Memulai Screen Pinning resmi Android secara aman untuk HP BYOD.
     * Memeriksa lockTaskModeState terlebih dahulu agar tidak crash pada Xiaomi/Oppo/Vivo.
     */
    fun startSafeKiosk(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) {
            return false
        }

        val currentState = getLockTaskModeState(activity)
        if (currentState != ActivityManager.LOCK_TASK_MODE_NONE) {
            return true
        }

        return try {
            activity.startLockTask()
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Menghentikan Screen Pinning secara aman hanya jika sedang dalam keadaan terkunci.
     * Mencegah IllegalArgumentException/SecurityException pada ROM Xiaomi/Oppo/Vivo.
     */
    fun stopSafeKiosk(activity: Activity): Boolean {
        val currentState = getLockTaskModeState(activity)
        if (currentState == ActivityManager.LOCK_TASK_MODE_NONE) {
            return true
        }

        return try {
            activity.stopLockTask()
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: Throwable) {
            false
        }
    }
}
