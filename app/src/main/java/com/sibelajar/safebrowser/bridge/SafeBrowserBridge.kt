/* Copyright (c) 2026 SiBelajar Tech. All rights reserved. */
package com.sibelajar.safebrowser.bridge

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.sibelajar.safebrowser.BuildConfig
import com.sibelajar.safebrowser.utils.PinSecurityHelper
import com.sibelajar.safebrowser.utils.UrlClassifier
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/**
 * Bridge JavaScript resmi SafeSiBelajar (`window.SiBelajarSafeBrowser`) dengan injeksi
 * `window.__SIBELAJAR_SAFE_BROWSER__` sejak awal dokumen, validasi origin ketat,
 * sinkronisasi PIN sekolah multi-tenant, dan pengirim event `sibelajar:safebrowser-violation`.
 */
class SafeBrowserBridge(
    context: Context,
    private val initialExamUrl: String,
    initialExamMode: UrlClassifier.ExamMode,
    private val callbacks: BridgeCallbacks
) {

    private val appContext = context.applicationContext

    enum class ViolationType {
        SPLIT_SCREEN,
        FLOATING_APP,
        WINDOW_BLUR,
        SCREENSHOT_ATTEMPT,
        COPY_PASTE,
        NATIVE_SECURITY
    }

    interface BridgeCallbacks {
        fun onExamFinishedFromWeb(originUrl: String)
        fun onExamLockedFromWeb(reason: String, originUrl: String)
        fun onUnauthorizedBridgeCall(methodName: String, originUrl: String?)
    }

    companion object {
        const val JS_INTERFACE_NAME = "SiBelajarSafeBrowser"
        const val VIOLATION_EVENT_NAME = "sibelajar:safebrowser-violation"
        const val APP_NAME = "SafeSiBelajar"

        /**
         * Skrip injeksi objek global `window.__SIBELAJAR_SAFE_BROWSER__` agar tersedia
         * sebelum React / portal SiBelajar melakukan mounting, lengkap dengan wrapper
         * `notifyExamFinished()` dan `notifyExamLocked(reason)` ke `window.SiBelajarSafeBrowser`.
         */
        fun buildDocumentStartScript(versionName: String = BuildConfig.VERSION_NAME): String {
            val safeVersion = JSONObject.quote(versionName)
            val safeAppName = JSONObject.quote(APP_NAME)
            return """
                (function() {
                  var payload = Object.freeze({
                    active: true,
                    version: $safeVersion,
                    platform: "android",
                    appName: $safeAppName,
                    notifyExamFinished: function() {
                      if (window.$JS_INTERFACE_NAME && typeof window.$JS_INTERFACE_NAME.notifyExamFinished === "function") {
                        window.$JS_INTERFACE_NAME.notifyExamFinished();
                      }
                    },
                    notifyExamLocked: function(reason) {
                      if (window.$JS_INTERFACE_NAME && typeof window.$JS_INTERFACE_NAME.notifyExamLocked === "function") {
                        window.$JS_INTERFACE_NAME.notifyExamLocked(reason == null ? "" : String(reason));
                      }
                    },
                    syncSupervisorConfig: function(pinHash, schoolScope) {
                      if (window.$JS_INTERFACE_NAME && typeof window.$JS_INTERFACE_NAME.syncSupervisorConfig === "function") {
                        window.$JS_INTERFACE_NAME.syncSupervisorConfig(
                          pinHash == null ? "" : String(pinHash),
                          schoolScope == null ? "" : String(schoolScope)
                        );
                      }
                    },
                    getAppInfoJson: function() {
                      if (window.$JS_INTERFACE_NAME && typeof window.$JS_INTERFACE_NAME.getAppInfoJson === "function") {
                        return window.$JS_INTERFACE_NAME.getAppInfoJson();
                      }
                      return JSON.stringify({ active: true, version: $safeVersion, platform: "android", appName: $safeAppName });
                    }
                  });
                  try {
                    Object.defineProperty(window, "__SIBELAJAR_SAFE_BROWSER__", {
                      value: payload,
                      writable: false,
                      configurable: false,
                      enumerable: true
                    });
                  } catch (e) {
                    window.__SIBELAJAR_SAFE_BROWSER__ = payload;
                  }
                })();
            """.trimIndent()
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeUrlRef = AtomicReference<String?>(initialExamUrl)
    private val examModeRef = AtomicReference<UrlClassifier.ExamMode>(initialExamMode)
    private var documentStartHandler: ScriptHandler? = null

    /**
     * Memperbarui mode ujian secara thread-safe (misal auto-upgrade domain White-Label ke SIBELAJAR).
     */
    fun updateExamMode(mode: UrlClassifier.ExamMode) {
        examModeRef.set(mode)
    }

    /**
     * Memperbarui URL aktif WebView (dipanggil dari WebViewClient di thread utama)
     * sebagai sumber kebenaran validasi origin untuk panggilan `@JavascriptInterface`.
     */
    fun updateActiveUrl(url: String?) {
        if (!url.isNullOrBlank()) {
            activeUrlRef.set(url)
        }
    }

    /**
     * Mendaftarkan JS interface & menyuntikkan skrip awal dokumen melalui AndroidX WebKit.
     */
    fun attachToWebView(webView: WebView) {
        webView.addJavascriptInterface(this, JS_INTERFACE_NAME)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                documentStartHandler = WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    buildDocumentStartScript(),
                    setOf("https://*", "http://*")
                )
            } catch (_: Throwable) {
                // Fallback aman ditangani melalui injectFallbackScript() pada onPageStarted/Finished
            }
        }
    }

    /**
     * Fallback injeksi aman untuk WebView lama yang belum mendukung DOCUMENT_START_SCRIPT.
     */
    fun injectFallbackScript(webView: WebView?) {
        webView ?: return
        val script = buildDocumentStartScript()
        mainHandler.post {
            try {
                webView.evaluateJavascript(script, null)
            } catch (_: Throwable) {
                // Abaikan bila WebView sedang dalam proses teardown
            }
        }
    }

    /**
     * Mengirim event pelanggaran hardware/kiosk ke halaman web SiBelajar:
     * `window.dispatchEvent(new CustomEvent('sibelajar:safebrowser-violation', ...))`
     */
    fun dispatchViolationEvent(
        webView: WebView?,
        type: ViolationType,
        detailMessage: String = ""
    ) {
        webView ?: return
        val eventPayload = JSONObject().apply {
            put("type", type.name)
            put("detail", detailMessage)
            put("timestamp", System.currentTimeMillis())
            put("platform", "android")
            put("appName", APP_NAME)
            put("version", BuildConfig.VERSION_NAME)
        }.toString()

        val js = """
            (function() {
              try {
                window.dispatchEvent(new CustomEvent("$VIOLATION_EVENT_NAME", {
                  detail: $eventPayload
                }));
              } catch (e) {}
            })();
        """.trimIndent()

        mainHandler.post {
            try {
                webView.evaluateJavascript(js, null)
            } catch (_: Throwable) {
                // Cegah crash jika WebView telah dihancurkan
            }
        }
    }

    /**
     * Membersihkan script handler & interface dari WebView saat Activity dihancurkan.
     */
    fun detachFromWebView(webView: WebView?) {
        try {
            documentStartHandler?.remove()
        } catch (_: Throwable) {
            // Abaikan error teardown OEM
        } finally {
            documentStartHandler = null
        }

        try {
            webView?.removeJavascriptInterface(JS_INTERFACE_NAME)
        } catch (_: Throwable) {
            // Abaikan bila interface sudah dilepas
        }
    }

    /**
     * Dipanggil portal ujian saat siswa resmi menyelesaikan ujian.
     * Tervalidasi ketat terhadap origin portal ujian aktif agar situs luar tidak dapat membuka Kiosk.
     */
    @JavascriptInterface
    fun notifyExamFinished() {
        val currentUrl = activeUrlRef.get()
        val currentMode = examModeRef.get()
        if (!UrlClassifier.isAuthorizedPortalOrigin(currentUrl, initialExamUrl, currentMode)) {
            mainHandler.post {
                callbacks.onUnauthorizedBridgeCall("notifyExamFinished", currentUrl)
            }
            return
        }

        val validatedUrl = currentUrl!!
        mainHandler.post {
            callbacks.onExamFinishedFromWeb(validatedUrl)
        }
    }

    /**
     * Dipanggil portal ujian saat sesi ujian dikunci oleh sistem/pengawas.
     */
    @JavascriptInterface
    fun notifyExamLocked(reason: String?) {
        val currentUrl = activeUrlRef.get()
        val currentMode = examModeRef.get()
        if (!UrlClassifier.isAuthorizedPortalOrigin(currentUrl, initialExamUrl, currentMode)) {
            mainHandler.post {
                callbacks.onUnauthorizedBridgeCall("notifyExamLocked", currentUrl)
            }
            return
        }

        val sanitizedReason = reason?.trim()?.take(200).orEmpty()
        val validatedUrl = currentUrl!!
        mainHandler.post {
            callbacks.onExamLockedFromWeb(sanitizedReason, validatedUrl)
        }
    }

    /**
     * Sinkronisasi hash PIN Pengawas & schoolScope unik per sekolah dari portal web sah.
     * Tetap kompatibel bila dipanggil tanpa `schoolScope`.
     */
    @JavascriptInterface
    fun syncSupervisorConfig(pinHash: String?) {
        syncSupervisorConfig(pinHash, null)
    }

    @JavascriptInterface
    fun syncSupervisorConfig(pinHash: String?, schoolScope: String?) {
        val currentUrl = activeUrlRef.get()
        val currentMode = examModeRef.get()
        if (!UrlClassifier.isAuthorizedPortalOrigin(currentUrl, initialExamUrl, currentMode)) {
            mainHandler.post {
                callbacks.onUnauthorizedBridgeCall("syncSupervisorConfig", currentUrl)
            }
            return
        }

        val portalHost = PinSecurityHelper.extractPortalHost(currentUrl) ?: return
        PinSecurityHelper.saveSyncedSchoolConfig(
            context = appContext,
            portalHost = portalHost,
            pinHashHex = pinHash,
            schoolScope = schoolScope
        )
    }

    /**
     * Mengembalikan informasi identitas aplikasi SafeSiBelajar dalam format JSON.
     */
    @JavascriptInterface
    fun getAppInfoJson(): String {
        return JSONObject().apply {
            put("active", true)
            put("version", BuildConfig.VERSION_NAME)
            put("platform", "android")
            put("appName", APP_NAME)
            put("mode", examModeRef.get().name)
        }.toString()
    }
}
