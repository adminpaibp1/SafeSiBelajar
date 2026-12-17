/* Copyright (c) 2026 SiBelajar Tech. All rights reserved. */
package com.sibelajar.safebrowser.ui

import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.sibelajar.safebrowser.core.BatteryStateReceiver
import com.sibelajar.safebrowser.core.KioskSecurityManager

/**
 * Activity dasar untuk seluruh layar ujian SafeSiBelajar.
 * Mengintegrasikan KioskSecurityManager, BatteryStateReceiver (grace window 10 detik),
 * Rescue Gesture (Volume Bawah + 5 ketukan cepat dalam 4 detik), penanganan keyboard IME
 * dan notch/status bar saat fullscreen, pemblokiran tombol Back modern, serta hook fokus jendela & multi-window.
 */
abstract class BaseExamActivity : AppCompatActivity() {

    companion object {
        private const val RESCUE_REQUIRED_TAPS = 5
        private const val RESCUE_WINDOW_MS = 4_000L
    }

    protected var isExamSessionActive: Boolean = false
        private set

    protected var isSupervisorDialogShowing: Boolean = false
    protected var isTemporaryWifiSwitchInProgress: Boolean = false
    protected var isFileChooserInProgress: Boolean = false
    protected var isWebPermissionRequestInProgress: Boolean = false

    protected var isBackBlocked: Boolean = true
        set(value) {
            field = value
            examBackPressedCallback.isEnabled = value
        }

    private var isVolumeDownHeld: Boolean = false
    private var rescueTapCount: Int = 0
    private var rescueFirstTapElapsedMs: Long = 0L

    private val batteryStateReceiver = BatteryStateReceiver(
        object : BatteryStateReceiver.Listener {
            override fun onBatteryStatusUpdated(
                levelPercent: Int,
                isLowBattery: Boolean,
                isCharging: Boolean
            ) {
                onExamBatteryStatusChanged(levelPercent, isLowBattery, isCharging)
            }

            override fun onBatteryLowGraceActivated(graceDurationMs: Long) {
                onExamBatteryLowGraceActivated(graceDurationMs)
            }
        }
    )

    private val examBackPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            onExamBackBlocked()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KioskSecurityManager.applyWindowSecurityFlags(window)
        onBackPressedDispatcher.addCallback(this, examBackPressedCallback)
    }

    override fun onStart() {
        super.onStart()
        batteryStateReceiver.register(this)
    }

    override fun onResume() {
        super.onResume()
        KioskSecurityManager.enableImmersiveMode(window)
        if (isExamSessionActive) {
            onExamPinStateChanged(KioskSecurityManager.isKioskPinned(this))
        }
    }

    override fun onPause() {
        isVolumeDownHeld = false
        resetRescueTapCounter()
        super.onPause()
    }

    override fun onStop() {
        batteryStateReceiver.unregister(this)
        super.onStop()
    }

    /**
     * Memantau tombol Volume Bawah tanpa memblokir pengaturan suara soal Listening.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            isVolumeDownHeld = true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            isVolumeDownHeld = false
            resetRescueTapCounter()
        }
        return super.onKeyUp(keyCode, event)
    }

    /**
     * Mendeteksi 5 ketukan cepat dalam 4 detik saat tombol Volume Bawah ditahan
     * (bekerja meskipun WebView sedang blank/hang) tanpa mengganggu sentuhan normal.
     */
    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev?.action == MotionEvent.ACTION_DOWN && isVolumeDownHeld) {
            registerRescueTap()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun registerRescueTap() {
        val now = SystemClock.elapsedRealtime()
        if (rescueTapCount == 0 || (now - rescueFirstTapElapsedMs) > RESCUE_WINDOW_MS) {
            rescueFirstTapElapsedMs = now
            rescueTapCount = 1
            return
        }

        rescueTapCount += 1
        if (rescueTapCount >= RESCUE_REQUIRED_TAPS) {
            resetRescueTapCounter()
            isVolumeDownHeld = false
            onRescueGestureTriggered()
        }
    }

    private fun resetRescueTapCounter() {
        rescueTapCount = 0
        rescueFirstTapElapsedMs = 0L
    }

    /**
     * Memeriksa apakah perangkat berada dalam masa toleransi 10 detik pasca ACTION_BATTERY_LOW.
     */
    protected fun isInBatteryGraceWindow(): Boolean {
        return batteryStateReceiver.isInBatteryGraceWindow()
    }

    /**
     * Memasang listener WindowInsets pada root layout agar keyboard virtual (IME),
     * notch/punch-hole, dan fallback status bar (bila OEM menolak immersive mode)
     * tidak pernah menutupi top bar 38dp maupun soal ujian.
     */
    protected fun attachExamWindowInsets(rootView: View) {
        KioskSecurityManager.enableImmersiveMode(window)

        val initialLeft = rootView.paddingLeft
        val initialTop = rootView.paddingTop
        val initialRight = rootView.paddingRight
        val initialBottom = rootView.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, windowInsets ->
            val imeInsets = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val statusBarInsets = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars())
            val isImeVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime())

            val topInset = maxOf(cutoutInsets.top, statusBarInsets.top)
            val bottomInset = maxOf(imeInsets.bottom, cutoutInsets.bottom)

            view.updatePadding(
                left = initialLeft + cutoutInsets.left,
                top = initialTop + topInset,
                right = initialRight + cutoutInsets.right,
                bottom = initialBottom + bottomInset
            )

            onExamKeyboardVisibilityChanged(isImeVisible, imeInsets.bottom)
            windowInsets
        }

        ViewCompat.requestApplyInsets(rootView)
    }

    /**
     * Memulai sesi ujian terkunci aman menggunakan Screen Pinning BYOD.
     */
    protected fun enterExamKioskMode(): Boolean {
        isExamSessionActive = true
        isBackBlocked = true
        KioskSecurityManager.applyWindowSecurityFlags(window)
        KioskSecurityManager.enableImmersiveMode(window)
        val started = KioskSecurityManager.startSafeKiosk(this)
        if (KioskSecurityManager.isKioskPinned(this)) {
            onExamPinStateChanged(true)
        }
        return started
    }

    /**
     * Mengakhiri sesi ujian dan melepas kunci layar dengan bersih.
     */
    protected fun exitExamKioskMode(): Boolean {
        isExamSessionActive = false
        isBackBlocked = false
        val stopped = KioskSecurityManager.stopSafeKiosk(this)
        KioskSecurityManager.disableImmersiveMode(window)
        onExamPinStateChanged(KioskSecurityManager.isKioskPinned(this))
        return stopped
    }

    /**
     * Memeriksa apakah perangkat masih dalam status ter-pin oleh siswa.
     */
    protected fun isCurrentlyPinned(): Boolean {
        return KioskSecurityManager.isKioskPinned(this)
    }

    override fun onMultiWindowModeChanged(
        isInMultiWindowMode: Boolean,
        newConfig: Configuration
    ) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        onExamMultiWindowChanged(isInMultiWindowMode, newConfig)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            KioskSecurityManager.enableImmersiveMode(window)
            if (isExamSessionActive) {
                onExamPinStateChanged(KioskSecurityManager.isKioskPinned(this))
            }
        }
        onExamWindowFocusChanged(hasFocus)
    }

    override fun onDestroy() {
        batteryStateReceiver.unregister(this)
        if (!isExamSessionActive) {
            KioskSecurityManager.clearWindowSecurityFlags(window)
        }
        super.onDestroy()
    }

    // --- Hook terbuka untuk Activity turunan ---

    protected open fun onExamBackBlocked() {
        // Implementasi umpan balik tombol Back diblokir pada Activity turunan
    }

    protected open fun onExamMultiWindowChanged(
        isInMultiWindowMode: Boolean,
        newConfig: Configuration
    ) {
        // Hook deteksi split-screen / picture-in-picture
    }

    protected open fun onExamWindowFocusChanged(hasFocus: Boolean) {
        // Hook kehilangan fokus jendela untuk debounce anti-false-positive
    }

    protected open fun onExamPinStateChanged(isPinned: Boolean) {
        // Hook perubahan status Screen Pinning BYOD
    }

    protected open fun onExamKeyboardVisibilityChanged(
        isVisible: Boolean,
        keyboardHeightPx: Int
    ) {
        // Hook opsional saat keyboard IME muncul/hilang di layar ujian
    }

    protected open fun onExamBatteryStatusChanged(
        levelPercent: Int,
        isLowBattery: Boolean,
        isCharging: Boolean
    ) {
        // Hook pembaruan indikator baterai rendah di UI
    }

    protected open fun onExamBatteryLowGraceActivated(graceDurationMs: Long) {
        // Hook aktivasi masa toleransi 10 detik saat dialog baterai lemah muncul
    }

    protected open fun onRescueGestureTriggered() {
        // Hook Rescue Gesture (Volume Bawah + 5 ketukan cepat dalam 4 detik)
    }
}
