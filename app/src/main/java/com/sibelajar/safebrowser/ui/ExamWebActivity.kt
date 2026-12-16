/* Copyright (c) 2026 SiBelajar Tech. All rights reserved. */
package com.sibelajar.safebrowser.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sibelajar.safebrowser.BuildConfig
import com.sibelajar.safebrowser.R
import com.sibelajar.safebrowser.bridge.SafeBrowserBridge
import com.sibelajar.safebrowser.core.KioskSecurityManager
import com.sibelajar.safebrowser.databinding.ActivityExamWebBinding
import com.sibelajar.safebrowser.databinding.DialogSupervisorMenuBinding
import com.sibelajar.safebrowser.databinding.DialogSupervisorPinBinding
import com.sibelajar.safebrowser.utils.PinSecurityHelper
import com.sibelajar.safebrowser.utils.PortalHistoryStore
import com.sibelajar.safebrowser.utils.UrlClassifier

/**
 * Mesin WebView ujian dual-engine SafeSiBelajar (SiBelajarSMA/SMP/SD, Google Form, & CBT Web).
 * Dilengkapi sistem anti-korban siswa (debounce fokus 2.5 detik, pengecualian dialog pengawas,
 * pemilih berkas soal, & baterai lemah, pemulihan offline/HTTP 502-504 main-frame dengan auto-retry
 * 3 detik, penjaga split-screen, Rescue Gesture Volume Bawah + 5 ketukan, serta Menu PIN Pengawas SHA-256).
 */
open class ExamWebActivity : BaseExamActivity(), SafeBrowserBridge.BridgeCallbacks {

    companion object {
        const val EXTRA_EXAM_URL = "extra_exam_url"
        const val EXTRA_IS_SCHOOL_PORTAL = "extra_is_school_portal"
        const val FOCUS_BLUR_DEBOUNCE_MS = 2_500L
        const val OFFLINE_RETRY_INTERVAL_MS = 3_000L
        const val PINNING_CHECK_DELAY_MS = 1_500L

        fun createIntent(
            context: Context,
            examUrl: String,
            isSchoolPortal: Boolean = false
        ): Intent {
            return Intent(context, ExamWebActivity::class.java).apply {
                putExtra(EXTRA_EXAM_URL, examUrl)
                putExtra(EXTRA_IS_SCHOOL_PORTAL, isSchoolPortal)
            }
        }
    }

    private lateinit var binding: ActivityExamWebBinding
    private lateinit var initialExamUrl: String
    private var currentActiveUrl: String? = null
    private lateinit var examMode: UrlClassifier.ExamMode
    private lateinit var safeBrowserBridge: SafeBrowserBridge

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeSupervisorDialog: AlertDialog? = null
    private var isTransitioningSupervisorDialog: Boolean = false

    private var hasMainFrameError: Boolean = false
    private var isOfflineOverlayVisible: Boolean = false
    private var isUserReloadInProgress: Boolean = false

    // Melacak apakah Screen Pinning sudah pernah terkonfirmasi aktif pada sesi ini (anti false-positive saat baru masuk)
    private var hasConfirmedPinningInSession: Boolean = false

    // Callback upload foto/berkas jawaban untuk <input type="file"> pada Google Form / CBT
    private var pendingFilePathCallback: ValueCallback<Array<Uri>>? = null

    // Pelacak anti-freeze (Xiaomi/Oppo) untuk memastikan WINDOW_BLUR tetap terkirim saat kembali ke layar depan
    private var focusLostElapsedMs: Long = 0L
    private var focusBlurReportedForCurrentLoss: Boolean = false

    protected var isExamFinished: Boolean = false
        private set

    private val wifiPanelLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        handleReturnFromWifiSettings()
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingFilePathCallback
        pendingFilePathCallback = null
        isFileChooserInProgress = false
        focusLostElapsedMs = 0L
        focusBlurReportedForCurrentLoss = false
        cancelPendingFocusBlur()

        val selectedUris = WebChromeClient.FileChooserParams.parseResult(
            result.resultCode,
            result.data
        )
        callback?.onReceiveValue(selectedUris)
    }

    private val pendingFocusBlurRunnable = Runnable {
        if (shouldReportWindowBlurViolation() && !focusBlurReportedForCurrentLoss) {
            focusBlurReportedForCurrentLoss = true
            safeBrowserBridge.dispatchViolationEvent(
                binding.examWebView,
                SafeBrowserBridge.ViolationType.WINDOW_BLUR,
                "Exam window lost foreground focus beyond 2.5s grace period"
            )
        }
    }

    private val pinningCheckRunnable = Runnable {
        updatePinningReminderBanner()
    }

    private val offlineAutoRetryRunnable = object : Runnable {
        override fun run() {
            if (!isOfflineOverlayVisible || isFinishing || isDestroyed) {
                return
            }
            performSafeReload(isAutoRetry = true)
            mainHandler.postDelayed(this, OFFLINE_RETRY_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityExamWebBinding.inflate(layoutInflater)
        setContentView(binding.root)

        attachExamWindowInsets(binding.examRoot)

        val resolvedUrl = resolveInitialExamUrl(intent)
        if (resolvedUrl.isNullOrBlank() || UrlClassifier.isDangerousExternalUrl(resolvedUrl)) {
            finish()
            return
        }

        initialExamUrl = resolvedUrl
        currentActiveUrl = resolvedUrl
        val isKnownSchoolPortal = intent?.getBooleanExtra(EXTRA_IS_SCHOOL_PORTAL, false) ?: false
        val savedPortalUrl = PortalHistoryStore.getSavedPortalUrl(this)
        examMode = UrlClassifier.classifyUrl(
            url = initialExamUrl,
            savedPortalUrl = savedPortalUrl,
            isKnownSchoolPortal = isKnownSchoolPortal
        )

        setupTopBarAndOverlays()
        configureExamWebView(binding.examWebView)

        enterExamKioskMode()
        schedulePinningStatusCheck()
        binding.examWebView.loadUrl(initialExamUrl)
    }

    override fun onResume() {
        super.onResume()
        if (isOfflineOverlayVisible) {
            startOfflineAutoRetry()
        }
        schedulePinningStatusCheck()
    }

    override fun onPause() {
        stopOfflineAutoRetry()
        mainHandler.removeCallbacks(pinningCheckRunnable)
        super.onPause()
    }

    private fun resolveInitialExamUrl(targetIntent: Intent?): String? {
        val extraUrl = targetIntent?.getStringExtra(EXTRA_EXAM_URL)?.trim()
        if (!extraUrl.isNullOrEmpty()) {
            return extraUrl
        }
        return UrlClassifier.extractDeepLink(targetIntent?.data)?.targetUrl
    }

    private fun setupTopBarAndOverlays() {
        renderExamModeBadge()

        // Muat ulang aman: DILARANG menghapus cache, cookies, atau IndexedDB
        binding.btnSafeReload.setOnClickListener {
            performSafeReload(isAutoRetry = false)
        }

        binding.btnOfflineSafeReload.setOnClickListener {
            performSafeReload(isAutoRetry = false)
        }

        // Tombol Keluar / Pengawas membuka Dialog PIN Pengawas (atau langsung keluar jika ujian selesai)
        binding.btnProctorExit.setOnClickListener {
            if (isExamFinished) {
                performSafeExit()
            } else {
                onProctorExitRequested()
            }
        }

        binding.btnSafeExitNow.setOnClickListener {
            performSafeExit()
        }

        // Pengingat sopan Screen Pinning BYOD (non-destruktif untuk HP dengan ROM tanpa pinning penuh)
        binding.btnActivateScreenPinning.setOnClickListener {
            enterExamKioskMode()
            schedulePinningStatusCheck()
        }
    }

    private fun renderExamModeBadge() {
        if (!::binding.isInitialized) return
        val modeLabelRes = when (examMode) {
            UrlClassifier.ExamMode.SIBELAJAR -> R.string.exam_mode_sibelajar
            UrlClassifier.ExamMode.GOOGLE_FORM -> R.string.exam_mode_google_form
            UrlClassifier.ExamMode.GENERIC_WEB -> R.string.exam_mode_generic
        }
        binding.tvExamModeBadge.setText(modeLabelRes)
    }

    private fun schedulePinningStatusCheck() {
        mainHandler.removeCallbacks(pinningCheckRunnable)
        mainHandler.postDelayed(pinningCheckRunnable, PINNING_CHECK_DELAY_MS)
    }

    private fun updatePinningReminderBanner() {
        if (!::binding.isInitialized || isFinishing || isDestroyed) return
        val pinnedNow = isCurrentlyPinned()
        if (pinnedNow) {
            hasConfirmedPinningInSession = true
        }
        val shouldShowReminder = isExamSessionActive &&
            !isExamFinished &&
            !isTemporaryWifiSwitchInProgress &&
            !pinnedNow
        binding.bannerPinningReminder.visibility = if (shouldShowReminder) View.VISIBLE else View.GONE
    }

    /**
     * Upgrade otomatis ke mode SIBELAJAR ketika halaman domain White-Label sekolah yang sah
     * memanggil JS Bridge SafeSiBelajar.
     */
    private fun upgradeExamModeToSiBelajar() {
        if (examMode == UrlClassifier.ExamMode.SIBELAJAR) return
        examMode = UrlClassifier.ExamMode.SIBELAJAR
        if (::safeBrowserBridge.isInitialized) {
            safeBrowserBridge.updateExamMode(UrlClassifier.ExamMode.SIBELAJAR)
        }
        renderExamModeBadge()
    }

    /**
     * Memuat ulang WebView secara aman tanpa menyentuh IndexedDB, localStorage, atau cache PWA.
     */
    protected fun performSafeReload(isAutoRetry: Boolean = false) {
        if (!::binding.isInitialized) return
        if (!isAutoRetry) {
            isUserReloadInProgress = true
        }
        hasMainFrameError = false
        binding.examWebView.reload()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureExamWebView(webView: WebView) {
        val settings = webView.settings

        // 1. Append User-Agent asli WebView dengan identitas SafeSiBelajar
        val baseUserAgent = settings.userAgentString.orEmpty()
        val suffix = "SiBelajarSafeBrowser/${BuildConfig.VERSION_NAME}"
        if (!baseUserAgent.contains("SiBelajarSafeBrowser/")) {
            settings.userAgentString = "$baseUserAgent $suffix".trim()
        }

        // 2. IndexedDB & Cache PWA persisten (JANGAN pernah dihapus saat reload/keluar)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.mediaPlaybackRequiresUserGesture = false

        // Ketatkan mixedContentMode: blokir konten campuran kecuali server dev lokal http://localhost / 10.0.2.2
        settings.mixedContentMode = if (UrlClassifier.isLocalDevHttpUrl(initialExamUrl)) {
            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        } else {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        // 3. Matikan Force Dark / Algorithmic Darkening sistem agar soal & gambar tidak rusak
        disableSystemForceDark(settings)

        // 4. Hardening keamanan WebView & anti copy-paste tanpa mengganggu <input>/<textarea>
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        settings.setSupportZoom(false)
        settings.setGeolocationEnabled(false)

        webView.isLongClickable = false
        webView.isHapticFeedbackEnabled = false
        webView.setOnLongClickListener {
            if (examMode == UrlClassifier.ExamMode.SIBELAJAR && isExamSessionActive && !isExamFinished) {
                safeBrowserBridge.dispatchViolationEvent(
                    webView,
                    SafeBrowserBridge.ViolationType.COPY_PASTE,
                    "Long press blocked in exam WebView"
                )
            }
            true
        }

        // 5. Pasang SafeBrowserBridge sejak awal dokumen
        safeBrowserBridge = SafeBrowserBridge(
            context = this,
            initialExamUrl = initialExamUrl,
            initialExamMode = examMode,
            callbacks = this
        )
        safeBrowserBridge.attachToWebView(webView)

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    binding.progressExamLoad.visibility = View.VISIBLE
                    binding.progressExamLoad.progress = newProgress
                } else {
                    binding.progressExamLoad.visibility = View.GONE
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                pendingFilePathCallback?.onReceiveValue(null)
                pendingFilePathCallback = filePathCallback

                val chooserIntent = runCatching {
                    fileChooserParams?.createIntent()
                }.getOrNull() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }

                return try {
                    isFileChooserInProgress = true
                    cancelPendingFocusBlur()
                    fileChooserLauncher.launch(
                        Intent.createChooser(
                            chooserIntent,
                            getString(R.string.exam_file_chooser_title)
                        )
                    )
                    true
                } catch (_: Throwable) {
                    isFileChooserInProgress = false
                    pendingFilePathCallback?.onReceiveValue(null)
                    pendingFilePathCallback = null
                    false
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val targetUrl = request?.url?.toString()
                val allowed = UrlClassifier.isAllowedNavigation(
                    targetUrl = targetUrl,
                    initialExamUrl = initialExamUrl,
                    mode = examMode
                )
                return !allowed
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                hasMainFrameError = false
                if (!url.isNullOrBlank()) currentActiveUrl = url
                safeBrowserBridge.updateActiveUrl(url)
                safeBrowserBridge.injectFallbackScript(view)
                binding.progressExamLoad.visibility = View.VISIBLE
            }

            override fun doUpdateVisitedHistory(
                view: WebView?,
                url: String?,
                isReload: Boolean
            ) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank()) currentActiveUrl = url
                safeBrowserBridge.updateActiveUrl(url)
                checkGoogleFormCompletion(url)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)

                // HANYA tampilkan Overlay Offline untuk kegagalan dokumen utama (main frame)
                if (request == null || !request.isForMainFrame) {
                    return
                }

                val errorCode = error?.errorCode ?: WebViewClient.ERROR_UNKNOWN
                val description = error?.description?.toString().orEmpty()

                // Abaikan ERR_ABORTED atau ERROR_HOST_LOOKUP yang dipicu pembatalan navigasi user
                val isAbortedError = description.contains("ERR_ABORTED", ignoreCase = true) ||
                    errorCode == -3
                val isCancelledHostLookup =
                    isUserReloadInProgress && errorCode == WebViewClient.ERROR_HOST_LOOKUP

                if (isAbortedError || isCancelledHostLookup) {
                    isUserReloadInProgress = false
                    return
                }

                hasMainFrameError = true
                isUserReloadInProgress = false
                showOfflineRecoveryOverlay(isServerBusy = false)
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request == null || !request.isForMainFrame) {
                    return
                }
                val statusCode = errorResponse?.statusCode ?: return
                if (statusCode == 502 || statusCode == 503 || statusCode == 504) {
                    hasMainFrameError = true
                    isUserReloadInProgress = false
                    showOfflineRecoveryOverlay(isServerBusy = true)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                isUserReloadInProgress = false
                if (!url.isNullOrBlank()) currentActiveUrl = url
                safeBrowserBridge.updateActiveUrl(url)
                safeBrowserBridge.injectFallbackScript(view)
                binding.progressExamLoad.visibility = View.GONE
                CookieManager.getInstance().flush()

                if (!hasMainFrameError) {
                    hideOfflineRecoveryOverlay()
                }
                checkGoogleFormCompletion(url)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun disableSystemForceDark(settings: WebSettings) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false)
        } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
            WebSettingsCompat.setForceDark(settings, WebSettingsCompat.FORCE_DARK_OFF)
        }
    }

    private fun showOfflineRecoveryOverlay(isServerBusy: Boolean = false) {
        isOfflineOverlayVisible = true
        binding.tvOfflineMessage.setText(
            if (isServerBusy) R.string.offline_overlay_server_busy else R.string.offline_overlay_message
        )
        binding.overlayOfflineRecovery.visibility = View.VISIBLE
        startOfflineAutoRetry()
    }

    private fun hideOfflineRecoveryOverlay() {
        isOfflineOverlayVisible = false
        binding.overlayOfflineRecovery.visibility = View.GONE
        stopOfflineAutoRetry()
    }

    private fun startOfflineAutoRetry() {
        mainHandler.removeCallbacks(offlineAutoRetryRunnable)
        mainHandler.postDelayed(offlineAutoRetryRunnable, OFFLINE_RETRY_INTERVAL_MS)
    }

    private fun stopOfflineAutoRetry() {
        mainHandler.removeCallbacks(offlineAutoRetryRunnable)
    }

    private fun checkGoogleFormCompletion(url: String?) {
        if (examMode == UrlClassifier.ExamMode.GOOGLE_FORM &&
            UrlClassifier.isGoogleFormSubmitted(url)
        ) {
            markExamCompletedAndUnlock()
        }
    }

    private fun markExamCompletedAndUnlock() {
        if (isExamFinished) return
        isExamFinished = true
        cancelPendingFocusBlur()
        mainHandler.removeCallbacks(pinningCheckRunnable)
        exitExamKioskMode()
        binding.bannerPinningReminder.visibility = View.GONE
        binding.overlaySplitScreenWarning.visibility = View.GONE
        binding.bannerExamSubmitted.visibility = View.VISIBLE

        // Pertahankan tombol top bar tetap ramping 34dp dengan ikon keluar hijau emerald (tidak melar)
        binding.btnProctorExit.setIconResource(R.drawable.ic_exit_safe)
        binding.btnProctorExit.iconTint = ColorStateList.valueOf(
            ContextCompat.getColor(this, R.color.emerald_primary_light)
        )
        binding.btnProctorExit.contentDescription = getString(R.string.exam_btn_safe_exit)
    }

    protected fun performSafeExit() {
        cancelPendingFocusBlur()
        stopOfflineAutoRetry()
        dismissSupervisorDialogSafely()
        exitExamKioskMode()
        finish()
    }

    // --- Dialog PIN Pengawas & Menu Darurat Pengawas ---

    protected open fun onProctorExitRequested() {
        showSupervisorPinDialog()
    }

    override fun onRescueGestureTriggered() {
        showSupervisorPinDialog()
    }

    private fun showSupervisorPinDialog() {
        if (isFinishing || isDestroyed) return
        if (activeSupervisorDialog?.isShowing == true) return

        cancelPendingFocusBlur()
        isSupervisorDialogShowing = true

        val pinBinding = DialogSupervisorPinBinding.inflate(layoutInflater)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.supervisor_pin_title)
            .setView(pinBinding.root)
            .setCancelable(true)
            .setNegativeButton(R.string.supervisor_btn_cancel, null)
            .setPositiveButton(R.string.supervisor_pin_btn_verify, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val inputPin = pinBinding.etSupervisorPin.text?.toString().orEmpty()
                val activePortalHost = PinSecurityHelper.extractPortalHost(
                    currentActiveUrl ?: initialExamUrl
                )
                if (PinSecurityHelper.verifyPin(
                        context = this,
                        inputPin = inputPin,
                        portalHost = activePortalHost,
                        examMode = examMode
                    )
                ) {
                    pinBinding.tilSupervisorPin.error = null
                    isTransitioningSupervisorDialog = true
                    dialog.dismiss()
                    showSupervisorMenuDialog()
                } else {
                    pinBinding.tilSupervisorPin.error = getString(R.string.supervisor_pin_wrong)
                }
            }
        }

        dialog.setOnDismissListener {
            if (!isTransitioningSupervisorDialog) {
                isSupervisorDialogShowing = false
                activeSupervisorDialog = null
            }
            isTransitioningSupervisorDialog = false
        }

        activeSupervisorDialog = dialog
        dialog.show()
    }

    private fun showSupervisorMenuDialog() {
        if (isFinishing || isDestroyed) return

        cancelPendingFocusBlur()
        isSupervisorDialogShowing = true

        val menuBinding = DialogSupervisorMenuBinding.inflate(layoutInflater)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.supervisor_menu_title)
            .setView(menuBinding.root)
            .setCancelable(true)
            .setNegativeButton(R.string.supervisor_menu_btn_close, null)
            .create()

        menuBinding.btnSupervisorSafeExit.setOnClickListener {
            dialog.dismiss()
            performSafeExit()
        }

        menuBinding.btnSupervisorSafeReload.setOnClickListener {
            dialog.dismiss()
            performSafeReload(isAutoRetry = false)
        }

        menuBinding.btnSupervisorWifiSettings.setOnClickListener {
            openSupervisorWifiPanel(dialog)
        }

        menuBinding.btnSupervisorChangePin.setOnClickListener {
            val isVisible = menuBinding.sectionChangePin.visibility == View.VISIBLE
            menuBinding.sectionChangePin.visibility = if (isVisible) View.GONE else View.VISIBLE
            menuBinding.tvPinChangeFeedback.visibility = View.GONE
        }

        menuBinding.btnSaveNewPin.setOnClickListener {
            val newPin = menuBinding.etNewSupervisorPin.text?.toString()?.trim().orEmpty()
            val confirmPin = menuBinding.etConfirmSupervisorPin.text?.toString()?.trim().orEmpty()

            menuBinding.tilNewSupervisorPin.error = null
            menuBinding.tilConfirmSupervisorPin.error = null
            menuBinding.tvPinChangeFeedback.visibility = View.GONE

            if (newPin.length < PinSecurityHelper.MIN_PIN_LENGTH || !newPin.all { it.isDigit() }) {
                menuBinding.tilNewSupervisorPin.error =
                    getString(R.string.supervisor_pin_invalid_length)
                return@setOnClickListener
            }

            if (newPin != confirmPin) {
                menuBinding.tilConfirmSupervisorPin.error =
                    getString(R.string.supervisor_pin_mismatch)
                return@setOnClickListener
            }

            if (PinSecurityHelper.updatePin(this, newPin)) {
                menuBinding.etNewSupervisorPin.text?.clear()
                menuBinding.etConfirmSupervisorPin.text?.clear()
                menuBinding.tvPinChangeFeedback.setText(R.string.supervisor_pin_saved)
                menuBinding.tvPinChangeFeedback.visibility = View.VISIBLE
            }
        }

        dialog.setOnDismissListener {
            isSupervisorDialogShowing = false
            activeSupervisorDialog = null
        }

        activeSupervisorDialog = dialog
        dialog.show()
    }

    private fun dismissSupervisorDialogSafely() {
        isTransitioningSupervisorDialog = false
        try {
            activeSupervisorDialog?.dismiss()
        } catch (_: Throwable) {
            // Abaikan bila jendela sudah tertutup
        } finally {
            activeSupervisorDialog = null
            isSupervisorDialogShowing = false
        }
    }

    private fun openSupervisorWifiPanel(dialog: AlertDialog) {
        isTemporaryWifiSwitchInProgress = true
        focusLostElapsedMs = 0L
        focusBlurReportedForCurrentLoss = false
        cancelPendingFocusBlur()
        dialog.dismiss()

        // Lepas Screen Pinning sementara tanpa mengakhiri sesi ujian atau WebView agar jawaban tetap hidup
        KioskSecurityManager.stopSafeKiosk(this)

        val launchedPanel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                wifiPanelLauncher.launch(Intent(Settings.Panel.ACTION_WIFI))
                true
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }

        if (!launchedPanel) {
            try {
                wifiPanelLauncher.launch(Intent(Settings.ACTION_WIFI_SETTINGS))
            } catch (_: Throwable) {
                handleReturnFromWifiSettings()
                Toast.makeText(
                    this,
                    R.string.supervisor_wifi_unavailable,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun handleReturnFromWifiSettings() {
        focusLostElapsedMs = 0L
        focusBlurReportedForCurrentLoss = false
        cancelPendingFocusBlur()

        if (isFinishing || isDestroyed || isExamFinished) {
            isTemporaryWifiSwitchInProgress = false
            return
        }

        enterExamKioskMode()
        isTemporaryWifiSwitchInProgress = false
        schedulePinningStatusCheck()
        if (isOfflineOverlayVisible) {
            performSafeReload(isAutoRetry = false)
        }
    }

    // --- Anti False-Positive Focus Debounce 2.5 Detik ---

    private fun shouldReportWindowBlurViolation(): Boolean {
        return !hasWindowFocus() &&
            isExamSessionActive &&
            !isExamFinished &&
            !isSupervisorDialogShowing &&
            !isTemporaryWifiSwitchInProgress &&
            !isFileChooserInProgress &&
            !isInBatteryGraceWindow() &&
            ::safeBrowserBridge.isInitialized
    }

    private fun cancelPendingFocusBlur() {
        mainHandler.removeCallbacks(pendingFocusBlurRunnable)
    }

    // --- Implementasi BridgeCallbacks ---

    override fun onExamFinishedFromWeb(originUrl: String) {
        if (examMode != UrlClassifier.ExamMode.GOOGLE_FORM) {
            upgradeExamModeToSiBelajar()
            markExamCompletedAndUnlock()
        }
    }

    override fun onExamLockedFromWeb(reason: String, originUrl: String) {
        if (examMode == UrlClassifier.ExamMode.GENERIC_WEB) {
            upgradeExamModeToSiBelajar()
        }
        isBackBlocked = true
    }

    override fun onUnauthorizedBridgeCall(methodName: String, originUrl: String?) {
        // Tolak diam-diam panggilan bridge dari origin tidak sah
    }

    // --- Penghubung Hook BaseExamActivity -> Anti-Korban & JS Bridge Event ---

    override fun onExamMultiWindowChanged(
        isInMultiWindowMode: Boolean,
        newConfig: Configuration
    ) {
        if (!::binding.isInitialized) return
        if (isTemporaryWifiSwitchInProgress) return

        if (isInMultiWindowMode && !isExamFinished) {
            binding.overlaySplitScreenWarning.visibility = View.VISIBLE
            if (isExamSessionActive && ::safeBrowserBridge.isInitialized) {
                safeBrowserBridge.dispatchViolationEvent(
                    binding.examWebView,
                    SafeBrowserBridge.ViolationType.SPLIT_SCREEN,
                    "Multi-window or split-screen detected"
                )
            }
        } else {
            binding.overlaySplitScreenWarning.visibility = View.GONE
        }
    }

    override fun onExamWindowFocusChanged(hasFocus: Boolean) {
        if (isTemporaryWifiSwitchInProgress || isFileChooserInProgress) {
            focusLostElapsedMs = 0L
            focusBlurReportedForCurrentLoss = false
            cancelPendingFocusBlur()
            return
        }

        if (hasFocus) {
            cancelPendingFocusBlur()
            val lostAt = focusLostElapsedMs
            val alreadyReported = focusBlurReportedForCurrentLoss
            focusLostElapsedMs = 0L
            focusBlurReportedForCurrentLoss = false

            // Anti-freeze Xiaomi/Oppo: jika fokus sempat hilang >= 2.5 detik dan timer sempat tertunda
            // saat Activity dibekukan di background, langsung kirim WINDOW_BLUR ke WebView yang kini aktif
            if (lostAt > 0L && !alreadyReported) {
                val elapsedLostMs = SystemClock.elapsedRealtime() - lostAt
                val canReportOnReturn = elapsedLostMs >= FOCUS_BLUR_DEBOUNCE_MS &&
                    isExamSessionActive &&
                    !isExamFinished &&
                    !isSupervisorDialogShowing &&
                    !isInBatteryGraceWindow() &&
                    ::safeBrowserBridge.isInitialized

                if (canReportOnReturn) {
                    safeBrowserBridge.dispatchViolationEvent(
                        binding.examWebView,
                        SafeBrowserBridge.ViolationType.WINDOW_BLUR,
                        "Exam window regained focus after ${elapsedLostMs}ms absence"
                    )
                }
            }

            updatePinningReminderBanner()
            return
        }

        // Pengecualian wajib anti-false-positive
        if (isSupervisorDialogShowing || isInBatteryGraceWindow() || isExamFinished || !isExamSessionActive) {
            focusLostElapsedMs = 0L
            focusBlurReportedForCurrentLoss = false
            cancelPendingFocusBlur()
            return
        }

        // Catat waktu mulai hilangnya fokus & jalankan debounce 2.5 detik sebelum WINDOW_BLUR
        if (focusLostElapsedMs == 0L) {
            focusLostElapsedMs = SystemClock.elapsedRealtime()
        }
        focusBlurReportedForCurrentLoss = false
        cancelPendingFocusBlur()
        mainHandler.postDelayed(pendingFocusBlurRunnable, FOCUS_BLUR_DEBOUNCE_MS)
    }

    override fun onExamPinStateChanged(isPinned: Boolean) {
        if (isTemporaryWifiSwitchInProgress || isFileChooserInProgress) return
        if (isPinned) {
            hasConfirmedPinningInSession = true
        }
        updatePinningReminderBanner()
        if (!isPinned && hasConfirmedPinningInSession && isExamSessionActive && !isExamFinished &&
            !isSupervisorDialogShowing && ::safeBrowserBridge.isInitialized
        ) {
            safeBrowserBridge.dispatchViolationEvent(
                binding.examWebView,
                SafeBrowserBridge.ViolationType.NATIVE_SECURITY,
                "Screen Pinning unpinned during active exam"
            )
        }
    }

    override fun onExamBatteryStatusChanged(
        levelPercent: Int,
        isLowBattery: Boolean,
        isCharging: Boolean
    ) {
        if (!::binding.isInitialized) return
        if (isLowBattery && !isCharging) {
            binding.tvLowBatteryIndicator.text =
                getString(R.string.exam_low_battery_format, levelPercent)
            binding.tvLowBatteryIndicator.visibility = View.VISIBLE
        } else {
            binding.tvLowBatteryIndicator.visibility = View.GONE
        }
    }

    override fun onExamBatteryLowGraceActivated(graceDurationMs: Long) {
        focusLostElapsedMs = 0L
        focusBlurReportedForCurrentLoss = false
        cancelPendingFocusBlur()
    }

    override fun onDestroy() {
        pendingFilePathCallback?.onReceiveValue(null)
        pendingFilePathCallback = null
        isFileChooserInProgress = false
        focusLostElapsedMs = 0L
        focusBlurReportedForCurrentLoss = false
        cancelPendingFocusBlur()
        mainHandler.removeCallbacks(pinningCheckRunnable)
        stopOfflineAutoRetry()
        dismissSupervisorDialogSafely()

        // Pastikan cookie/sesi tersimpan sebelum WebView dibersihkan (JANGAN hapus IndexedDB/cache)
        CookieManager.getInstance().flush()

        if (::binding.isInitialized) {
            val webView = binding.examWebView
            if (::safeBrowserBridge.isInitialized) {
                safeBrowserBridge.detachFromWebView(webView)
            }
            webView.stopLoading()
            webView.webChromeClient = null
            webView.webViewClient = WebViewClient()
            webView.onPause()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.removeAllViews()
            webView.destroy()
        }
        super.onDestroy()
    }
}
