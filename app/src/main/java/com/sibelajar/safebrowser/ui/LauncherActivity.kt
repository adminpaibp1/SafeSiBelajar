/* Copyright (c) 2026 SiBelajar Tech. All rights reserved. */
package com.sibelajar.safebrowser.ui

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sibelajar.safebrowser.BuildConfig
import com.sibelajar.safebrowser.R
import com.sibelajar.safebrowser.databinding.ActivityLauncherBinding
import com.sibelajar.safebrowser.databinding.DialogPrivacyAboutBinding
import com.sibelajar.safebrowser.databinding.DialogSupervisorMenuBinding
import com.sibelajar.safebrowser.databinding.DialogSupervisorPinBinding
import com.sibelajar.safebrowser.utils.AppUpdateChecker
import com.sibelajar.safebrowser.utils.PinSecurityHelper
import com.sibelajar.safebrowser.utils.PortalHistoryStore
import com.sibelajar.safebrowser.utils.UrlClassifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Beranda Akademik SafeSiBelajar (DayNight Emerald-Gold & Slate Akademik).
 * Menyediakan pemindai QR instan, akses cepat Portal Sekolah tersimpan, kartu kesiapan BYOD,
 * input URL manual dengan validasi HTTPS, riwayat tautan ujian, deep-link `sibelajarsma://exam`,
 * pengaturan PIN Pengawas, serta informasi Privasi (UU PDP) & Hak Cipta resmi.
 */
class LauncherActivity : AppCompatActivity() {

    companion object {
        private const val STATE_PENDING_EXAM_ID = "state_pending_exam_id"
    }

    private lateinit var binding: ActivityLauncherBinding
    private var pendingExamId: String? = null
    private var activeDialog: AlertDialog? = null
    private val updateCheckScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val qrScannerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val scanned = result.data?.getStringExtra(QRScannerActivity.EXTRA_SCANNED_CONTENT)
                ?.trim()
                .orEmpty()
            if (scanned.isNotEmpty()) {
                handleScannedQrContent(scanned)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureEdgeToEdgeSystemBars()

        binding = ActivityLauncherBinding.inflate(layoutInflater)
        setContentView(binding.root)

        pendingExamId = savedInstanceState?.getString(STATE_PENDING_EXAM_ID)

        applySafeWindowInsets()
        setupHeader()
        setupActions()
        renderPortalAndHistory()
        renderPendingDeepLinkBanner()

        handleIncomingDeepLink(intent)
        checkAppUpdateSilently()
    }

    override fun onResume() {
        super.onResume()
        renderPortalAndHistory()
        AppUpdateChecker.resumePendingInstallIfPermitted(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingDeepLink(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PENDING_EXAM_ID, pendingExamId)
    }

    override fun onDestroy() {
        updateCheckScope.cancel()
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    private fun configureEdgeToEdgeSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val isNightMode =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isNightMode
        controller.isAppearanceLightNavigationBars = !isNightMode
    }

    private fun applySafeWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.launcherRoot) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun setupHeader() {
        binding.tvAppVersion.text = getString(R.string.launcher_version_format, BuildConfig.VERSION_NAME)
        binding.btnPrivacyAbout.text =
            getString(R.string.launcher_footer_institutional_format, BuildConfig.VERSION_NAME)
    }

    private fun setupActions() {
        binding.btnScanQr.setOnClickListener {
            binding.tilManualUrl.error = null
            qrScannerLauncher.launch(QRScannerActivity.createIntent(this))
        }

        binding.btnContinuePortal.setOnClickListener {
            val savedPortal = PortalHistoryStore.getSavedPortalUrl(this) ?: return@setOnClickListener
            val targetUrl = resolveWithPendingExamId(savedPortal)
            launchExamSession(targetUrl, saveAsPrimaryPortal = true)
        }

        binding.btnClearPortal.setOnClickListener {
            PortalHistoryStore.clearSavedPortalUrl(this)
            renderPortalAndHistory()
        }

        binding.btnCancelPendingDeepLink.setOnClickListener {
            pendingExamId = null
            renderPendingDeepLinkBanner()
        }

        binding.btnOpenManualUrl.setOnClickListener {
            submitManualUrl()
        }

        binding.etManualUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                submitManualUrl()
                true
            } else {
                false
            }
        }

        binding.btnToggleManualAccordion.setOnClickListener {
            val shouldExpand = binding.containerManualAndHistory.visibility != View.VISIBLE
            binding.containerManualAndHistory.visibility = if (shouldExpand) View.VISIBLE else View.GONE
            binding.btnToggleManualAccordion.setText(
                if (shouldExpand) {
                    R.string.launcher_toggle_manual_expanded
                } else {
                    R.string.launcher_toggle_manual_collapsed
                }
            )
            binding.btnToggleManualAccordion.setIconResource(
                if (shouldExpand) {
                    R.drawable.ic_chevron_up
                } else {
                    R.drawable.ic_chevron_down
                }
            )
        }

        binding.btnSupervisorPinSettings.setOnClickListener {
            showVerifyCurrentPinDialog()
        }

        binding.btnPrivacyAbout.setOnClickListener {
            showPrivacyAndAboutDialog()
        }
    }

    private fun submitManualUrl() {
        val rawInput = binding.etManualUrl.text?.toString().orEmpty()
        val normalized = PortalHistoryStore.normalizeUserInputUrl(rawInput)
        if (normalized == null) {
            binding.tilManualUrl.error = getString(R.string.launcher_manual_url_invalid)
            return
        }

        binding.tilManualUrl.error = null
        binding.etManualUrl.setText("")

        val finalUrl = if (!pendingExamId.isNullOrBlank()) {
            PortalHistoryStore.savePortalUrl(this, normalized)
            resolveWithPendingExamId(normalized)
        } else {
            normalized
        }

        launchExamSession(finalUrl, saveAsPrimaryPortal = false)
    }

    private fun handleScannedQrContent(rawContent: String) {
        val parsedUri = runCatching { Uri.parse(rawContent) }.getOrNull()
        if (parsedUri != null &&
            UrlClassifier.isSupportedDeepLinkScheme(parsedUri.scheme) &&
            parsedUri.host.equals(BuildConfig.DEEP_LINK_HOST, ignoreCase = true)
        ) {
            handleDeepLinkUri(parsedUri)
            return
        }

        if (UrlClassifier.isStudentLoginCardQr(rawContent)) {
            val savedPortal = PortalHistoryStore.getSavedPortalUrl(this)
            if (savedPortal != null) {
                Toast.makeText(
                    this,
                    R.string.launcher_qr_login_card_redirect,
                    Toast.LENGTH_LONG
                ).show()
                val targetUrl = resolveWithPendingExamId(savedPortal)
                launchExamSession(targetUrl, saveAsPrimaryPortal = true)
            } else {
                Toast.makeText(
                    this,
                    R.string.launcher_qr_login_card_need_portal,
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }

        val normalized = PortalHistoryStore.normalizeUserInputUrl(rawContent)
        if (normalized == null) {
            Toast.makeText(this, R.string.launcher_qr_invalid_result, Toast.LENGTH_LONG).show()
            return
        }

        val finalUrl = if (!pendingExamId.isNullOrBlank()) {
            PortalHistoryStore.savePortalUrl(this, normalized)
            resolveWithPendingExamId(normalized)
        } else {
            normalized
        }

        // QR non-Google-Form (termasuk domain White-Label sekolah seperti belajar.sdn220.sch.id)
        // langsung ditandai sebagai Portal Sekolah Utama agar fitur SiBelajar & auto-unlock aktif
        val isNonGoogleFormPortal =
            UrlClassifier.classifyUrl(normalized) != UrlClassifier.ExamMode.GOOGLE_FORM
        launchExamSession(finalUrl, saveAsPrimaryPortal = isNonGoogleFormPortal)
    }

    private fun handleIncomingDeepLink(targetIntent: Intent?) {
        val dataUri = targetIntent?.data ?: return
        handleDeepLinkUri(dataUri)
    }

    private fun handleDeepLinkUri(dataUri: Uri) {
        if (!UrlClassifier.isSupportedDeepLinkScheme(dataUri.scheme) ||
            !dataUri.host.equals(BuildConfig.DEEP_LINK_HOST, ignoreCase = true)
        ) {
            return
        }

        val payload = UrlClassifier.extractDeepLink(dataUri) ?: return
        val explicitUrlParam = dataUri.getQueryParameter("url")?.trim()?.takeIf { it.isNotEmpty() }

        // 1. Jika deep-link membawa parameter url=https://... yang tervalidasi aman, buka langsung
        //    dan simpan otomatis sebagai Portal Sekolah bila bukan Google Form
        if (explicitUrlParam != null) {
            val safeExplicitUrl = PortalHistoryStore.normalizeUserInputUrl(explicitUrlParam)
            if (safeExplicitUrl != null && !UrlClassifier.isDangerousExternalUrl(safeExplicitUrl)) {
                pendingExamId = null
                renderPendingDeepLinkBanner()
                val isNonGoogleFormPortal =
                    UrlClassifier.classifyUrl(safeExplicitUrl) != UrlClassifier.ExamMode.GOOGLE_FORM
                launchExamSession(safeExplicitUrl, saveAsPrimaryPortal = isNonGoogleFormPortal)
                return
            }
        }

        // 2. Jika deep-link membawa parameter id=<contentId>
        val examId = payload.examId
        if (!examId.isNullOrBlank()) {
            val savedPortal = PortalHistoryStore.getSavedPortalUrl(this)
            if (savedPortal != null) {
                pendingExamId = null
                renderPendingDeepLinkBanner()
                val targetUrl = PortalHistoryStore.buildPortalExamUrl(savedPortal, examId)
                launchExamSession(targetUrl, saveAsPrimaryPortal = true)
            } else {
                // Belum ada portal sekolah tersimpan: simpan sementara & tampilkan petunjuk ramah
                pendingExamId = examId
                renderPendingDeepLinkBanner()
            }
        }
    }

    private fun resolveWithPendingExamId(baseUrl: String): String {
        val currentPendingId = pendingExamId
        return if (!currentPendingId.isNullOrBlank()) {
            pendingExamId = null
            renderPendingDeepLinkBanner()
            PortalHistoryStore.buildPortalExamUrl(baseUrl, currentPendingId)
        } else {
            baseUrl
        }
    }

    private fun launchExamSession(url: String, saveAsPrimaryPortal: Boolean) {
        val recordedUrl = PortalHistoryStore.recordExamUrl(
            context = this,
            rawUrl = url,
            saveAsPrimaryPortal = saveAsPrimaryPortal
        ) ?: return

        val savedPortal = PortalHistoryStore.getSavedPortalUrl(this)
        val isSchoolPortal =
            saveAsPrimaryPortal ||
                UrlClassifier.classifyUrl(recordedUrl, savedPortal) == UrlClassifier.ExamMode.SIBELAJAR

        renderPortalAndHistory()
        startActivity(
            ExamWebActivity.createIntent(
                context = this,
                examUrl = recordedUrl,
                isSchoolPortal = isSchoolPortal
            )
        )
    }

    private fun renderPendingDeepLinkBanner() {
        val currentPendingId = pendingExamId
        if (currentPendingId.isNullOrBlank()) {
            binding.cardPendingDeepLink.visibility = View.GONE
        } else {
            binding.tvPendingDeepLinkTitle.text =
                getString(R.string.launcher_pending_deeplink_title, currentPendingId)
            binding.cardPendingDeepLink.visibility = View.VISIBLE
        }
    }

    private fun renderPortalAndHistory() {
        val savedPortal = PortalHistoryStore.getSavedPortalUrl(this)
        if (savedPortal != null) {
            binding.tvSavedPortalUrl.text = formatInstitutionalPortalLabel(savedPortal)
            binding.cardSavedPortal.visibility = View.VISIBLE
            binding.cardReadyFirstRun.visibility = View.GONE
        } else {
            binding.cardSavedPortal.visibility = View.GONE
            binding.cardReadyFirstRun.visibility = View.VISIBLE
        }

        val historyItems = PortalHistoryStore.getHistory(this)
        binding.historyListContainer.removeAllViews()

        if (historyItems.isEmpty()) {
            binding.tvHistoryEmpty.visibility = View.VISIBLE
            return
        }

        binding.tvHistoryEmpty.visibility = View.GONE
        for (entry in historyItems) {
            binding.historyListContainer.addView(createHistoryRowView(entry))
        }
    }

    private fun createHistoryRowView(entry: PortalHistoryStore.HistoryEntry): View {
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dpToPx(8)
            }
            radius = dpToPx(10).toFloat()
            cardElevation = 0f
            strokeWidth = dpToPx(1)
            strokeColor = resolveThemeColor(com.google.android.material.R.attr.colorOutline)
            setCardBackgroundColor(
                resolveThemeColor(com.google.android.material.R.attr.colorSurfaceVariant)
            )
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val targetUrl = resolveWithPendingExamId(entry.url)
                launchExamSession(targetUrl, saveAsPrimaryPortal = false)
            }
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(12), dpToPx(10), dpToPx(8), dpToPx(10))
        }

        val textColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvLabel = TextView(this).apply {
            text = entry.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(resolveThemeColor(com.google.android.material.R.attr.colorOnSurface))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        val tvUrl = TextView(this).apply {
            text = entry.url
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(resolveThemeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }

        textColumn.addView(tvLabel)
        textColumn.addView(tvUrl)

        val btnDelete = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = getString(R.string.launcher_history_delete_label)
            contentDescription = getString(R.string.launcher_history_delete_cd)
            minWidth = 0
            minimumWidth = 0
            minHeight = dpToPx(36)
            setPadding(dpToPx(10), 0, dpToPx(10), 0)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setOnClickListener {
                PortalHistoryStore.removeHistoryEntry(this@LauncherActivity, entry.url)
                renderPortalAndHistory()
            }
        }

        row.addView(textColumn)
        row.addView(btnDelete)
        card.addView(row)
        return card
    }

    private fun showVerifyCurrentPinDialog() {
        activeDialog?.dismiss()
        val pinBinding = DialogSupervisorPinBinding.inflate(layoutInflater)
        val savedPortalUrl = PortalHistoryStore.getSavedPortalUrl(this)
        val portalHost = PinSecurityHelper.extractPortalHost(savedPortalUrl)
        val verifyMode = if (savedPortalUrl != null) {
            UrlClassifier.ExamMode.SIBELAJAR
        } else {
            UrlClassifier.ExamMode.GENERIC_WEB
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.launcher_btn_pin_settings)
            .setMessage(R.string.launcher_pin_verify_for_settings)
            .setView(pinBinding.root)
            .setNegativeButton(R.string.supervisor_btn_cancel, null)
            .setPositiveButton(R.string.supervisor_pin_btn_verify, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val remainingCooldown = PinSecurityHelper.getRemainingCooldownSeconds()
                if (remainingCooldown > 0) {
                    pinBinding.tilSupervisorPin.error =
                        getString(R.string.supervisor_pin_cooldown, remainingCooldown)
                    return@setOnClickListener
                }

                val inputPin = pinBinding.etSupervisorPin.text?.toString().orEmpty()
                if (PinSecurityHelper.verifyPin(
                        context = this,
                        inputPin = inputPin,
                        portalHost = portalHost,
                        examMode = verifyMode
                    )
                ) {
                    PinSecurityHelper.resetPinCooldown()
                    pinBinding.tilSupervisorPin.error = null
                    dialog.dismiss()
                    showChangeSupervisorPinDialog()
                } else {
                    val cooldownSeconds = PinSecurityHelper.recordFailedPinAttempt()
                    pinBinding.tilSupervisorPin.error = if (cooldownSeconds > 0) {
                        getString(R.string.supervisor_pin_cooldown, cooldownSeconds)
                    } else {
                        getString(R.string.supervisor_pin_wrong)
                    }
                }
            }
        }

        activeDialog = dialog
        dialog.show()
    }

    private fun showChangeSupervisorPinDialog() {
        activeDialog?.dismiss()
        val menuBinding = DialogSupervisorMenuBinding.inflate(layoutInflater)

        // Tampilkan khusus formulir ubah PIN tanpa tombol sesi ujian menggunakan ID eksplisit
        menuBinding.tvSupervisorMenuDesc.visibility = View.GONE
        menuBinding.btnSupervisorSafeExit.visibility = View.GONE
        menuBinding.btnSupervisorSafeReload.visibility = View.GONE
        menuBinding.btnSupervisorWifiSettings.visibility = View.GONE
        menuBinding.btnSupervisorChangePin.visibility = View.GONE
        menuBinding.btnSupervisorBypassPinning.visibility = View.GONE
        menuBinding.sectionChangePin.visibility = View.VISIBLE

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.launcher_pin_change_title)
            .setMessage(R.string.launcher_pin_change_desc)
            .setView(menuBinding.root)
            .setNegativeButton(R.string.supervisor_menu_btn_close, null)
            .create()

        menuBinding.btnSaveNewPin.setOnClickListener {
            val newPin = menuBinding.etNewSupervisorPin.text?.toString().orEmpty().trim()
            val confirmPin = menuBinding.etConfirmSupervisorPin.text?.toString().orEmpty().trim()

            menuBinding.tilNewSupervisorPin.error = null
            menuBinding.tilConfirmSupervisorPin.error = null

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
                Toast.makeText(this, R.string.supervisor_pin_saved, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }

        activeDialog = dialog
        dialog.show()
    }

    private fun showPrivacyAndAboutDialog() {
        activeDialog?.dismiss()
        val privacyBinding = DialogPrivacyAboutBinding.inflate(layoutInflater)
        privacyBinding.tvPrivacyAppVersion.text =
            getString(R.string.launcher_version_format, BuildConfig.VERSION_NAME)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.privacy_dialog_title)
            .setView(privacyBinding.root)
            .setPositiveButton(R.string.privacy_btn_close, null)
            .create()

        activeDialog = dialog
        dialog.show()
    }

    /**
     * Pengecekan pembaruan APK secara senyap KHUSUS di Beranda (tidak pernah dijalankan di layar ujian).
     */
    private fun checkAppUpdateSilently() {
        updateCheckScope.launch {
            val manifest = AppUpdateChecker.checkForUpdate() ?: return@launch
            if (isFinishing || isDestroyed) return@launch
            if (manifest.versionCode > BuildConfig.VERSION_CODE) {
                showAppUpdateAvailableDialog(manifest)
            }
        }
    }

    private fun showAppUpdateAvailableDialog(manifest: AppUpdateChecker.UpdateManifest) {
        if (activeDialog?.isShowing == true) return
        val changelogBody = manifest.changelog.ifBlank {
            getString(R.string.update_dialog_default_changelog)
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.update_dialog_title, manifest.versionName))
            .setMessage(changelogBody)
            .setCancelable(true)
            .setNegativeButton(R.string.update_btn_later, null)
            .setPositiveButton(R.string.update_btn_now) { _, _ ->
                AppUpdateChecker.downloadAndInstallApk(
                    context = this,
                    apkUrl = manifest.apkUrl,
                    versionName = manifest.versionName,
                    onDownloadStarted = {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(
                                this,
                                R.string.update_download_started,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    onError = { message ->
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                        }
                    }
                )
            }
            .create()

        activeDialog = dialog
        dialog.show()
    }

    private fun formatInstitutionalPortalLabel(rawUrl: String): String {
        val cleanHost = runCatching { Uri.parse(rawUrl).host }
            .getOrNull()
            ?.removePrefix("www.")
            ?.trim()
            .orEmpty()
        return if (cleanHost.isNotEmpty()) {
            getString(R.string.launcher_saved_portal_institution_format, cleanHost)
        } else {
            getString(R.string.launcher_saved_portal_title)
        }
    }

    private fun resolveThemeColor(attrResId: Int): Int {
        val typedValue = TypedValue()
        theme.resolveAttribute(attrResId, typedValue, true)
        return typedValue.data
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }
}
