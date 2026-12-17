/* Copyright (c) 2026 SiBelajar Tech. All rights reserved. */
package com.sibelajar.safebrowser.utils

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.sibelajar.safebrowser.BuildConfig
import com.sibelajar.safebrowser.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Pemeriksa & pemasang pembaruan APK langsung (In-App Direct Auto-Update) tanpa Google Play Store.
 * Menggunakan `HttpURLConnection` + Coroutines bawaan, `DownloadManager` resmi Android (dengan fallback
 * stream aman ke internal cache), verifikasi izin `canRequestPackageInstalls()` Android 8–14,
 * serta pemasangan via `FileProvider` (`ACTION_VIEW` + `FLAG_GRANT_READ_URI_PERMISSION`).
 */
object AppUpdateChecker {

    /**
     * URL default manifest versi JSON resmi dari repositori GitHub SafeSiBelajar.
     * Format JSON:
     * { "versionCode": 3, "versionName": "1.0.2", "apkUrl": "https://...", "changelog": "..." }
     */
    const val DEFAULT_UPDATE_MANIFEST_URL =
        "https://raw.githubusercontent.com/adminpaibp1/SafeSiBelajar/main/version.json"

    private const val PREFS_UPDATE_STATE = "safesibelajar_update_state"
    private const val KEY_PENDING_APK_PATH = "pending_apk_path"
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val APK_FILE_NAME = "SafeSiBelajar-update.apk"
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val RECEIVER_TIMEOUT_MS = 10 * 60_000L

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeDownloadReceiver: BroadcastReceiver? = null
    private var activeReceiverCleanupRunnable: Runnable? = null

    /**
     * Melanjutkan pemasangan APK otomatis ketika pengguna kembali dari layar Pengaturan
     * "Izinkan dari sumber ini" (Android 8–14) dan izin kini sudah diberikan.
     */
    fun resumePendingInstallIfPermitted(context: Context): Boolean {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !appContext.packageManager.canRequestPackageInstalls()
        ) {
            return false
        }

        val pendingPath = getPendingApkPath(appContext) ?: return false
        val pendingFile = File(pendingPath)
        if (!pendingFile.exists() || pendingFile.length() <= 0L) {
            clearPendingApkPath(appContext)
            return false
        }

        clearPendingApkPath(appContext)
        return triggerApkInstall(appContext, pendingFile)
    }

    private fun savePendingApkPath(context: Context, path: String) {
        context.applicationContext
            .getSharedPreferences(PREFS_UPDATE_STATE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PENDING_APK_PATH, path)
            .apply()
    }

    private fun getPendingApkPath(context: Context): String? {
        return context.applicationContext
            .getSharedPreferences(PREFS_UPDATE_STATE, Context.MODE_PRIVATE)
            .getString(KEY_PENDING_APK_PATH, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun clearPendingApkPath(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_UPDATE_STATE, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_PENDING_APK_PATH)
            .apply()
    }

    data class UpdateManifest(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val changelog: String
    )

    /**
     * Mengecek file manifest JSON di background secara senyap.
     * Mengembalikan [UpdateManifest] hanya jika `versionCode > BuildConfig.VERSION_CODE`
     * dan `apkUrl` menggunakan skema HTTPS yang aman; selain itu mengembalikan `null`.
     */
    suspend fun checkForUpdate(
        manifestUrl: String = DEFAULT_UPDATE_MANIFEST_URL
    ): UpdateManifest? = withContext(Dispatchers.IO) {
        if (!isSafeHttpsUrl(manifestUrl)) return@withContext null

        var connection: HttpURLConnection? = null
        try {
            connection = (URL(manifestUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "SafeSiBelajar/${BuildConfig.VERSION_NAME}")
            }

            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                return@withContext null
            }

            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val manifest = parseManifestJson(body) ?: return@withContext null

            if (manifest.versionCode > BuildConfig.VERSION_CODE && isSafeHttpsUrl(manifest.apkUrl)) {
                manifest
            } else {
                null
            }
        } catch (_: Throwable) {
            // Silent fail saat perangkat offline atau server belum tersedia
            null
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Mem-parsing JSON manifest versi ke model [UpdateManifest].
     */
    fun parseManifestJson(rawJson: String): UpdateManifest? {
        return try {
            val json = JSONObject(rawJson)
            val versionCode = json.optInt("versionCode", -1)
            val versionName = json.optString("versionName", "").trim()
            val apkUrl = json.optString("apkUrl", "").trim()
            val changelog = json.optString("changelog", "").trim()

            if (versionCode <= 0 || versionName.isEmpty() || !isSafeHttpsUrl(apkUrl)) {
                null
            } else {
                UpdateManifest(
                    versionCode = versionCode,
                    versionName = versionName,
                    apkUrl = apkUrl,
                    changelog = changelog
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Mengunduh APK via `DownloadManager` resmi Android ke external cache (`apk_downloads`)
     * dan otomatis memicu pemasangan via `FileProvider` saat unduhan selesai.
     * Bila `DownloadManager` atau external cache tidak tersedia, otomatis fallback ke stream aman
     * menuju internal cache (`apk_internal`).
     */
    fun downloadAndInstallApk(
        context: Context,
        apkUrl: String,
        versionName: String = "",
        onDownloadStarted: (() -> Unit)? = null,
        onError: ((String) -> Unit)? = null
    ) {
        val appContext = context.applicationContext
        if (!isSafeHttpsUrl(apkUrl)) {
            postToMain { onError?.invoke(appContext.getString(R.string.update_download_failed)) }
            return
        }

        val downloadManager = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
        val externalCache = appContext.externalCacheDir

        if (downloadManager != null && externalCache != null) {
            try {
                val targetFile = File(externalCache, APK_FILE_NAME)
                if (targetFile.exists()) {
                    targetFile.delete()
                }

                val title = if (versionName.isNotBlank()) {
                    "${appContext.getString(R.string.update_download_title)} (v$versionName)"
                } else {
                    appContext.getString(R.string.update_download_title)
                }

                val request = DownloadManager.Request(Uri.parse(apkUrl))
                    .setTitle(title)
                    .setDescription(appContext.getString(R.string.update_download_desc))
                    .setMimeType(APK_MIME_TYPE)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationUri(Uri.fromFile(targetFile))
                    .setAllowedOverMetered(true)
                    .setAllowedOverRoaming(true)

                val downloadId = downloadManager.enqueue(request)
                registerDownloadCompletionReceiver(appContext, downloadManager, downloadId, targetFile, onError)
                postToMain { onDownloadStarted?.invoke() }
                return
            } catch (_: Throwable) {
                // Lanjut ke fallback stream internal cache yang aman di semua ROM
            }
        }

        downloadViaHttpFallback(appContext, apkUrl, onDownloadStarted, onError)
    }

    private fun unregisterActiveDownloadReceiver(appContext: Context) {
        activeReceiverCleanupRunnable?.let { mainHandler.removeCallbacks(it) }
        activeReceiverCleanupRunnable = null
        activeDownloadReceiver?.let { existing ->
            try {
                appContext.unregisterReceiver(existing)
            } catch (_: Throwable) {
                // Abaikan bila receiver sudah dilepas
            }
        }
        activeDownloadReceiver = null
    }

    private fun registerDownloadCompletionReceiver(
        appContext: Context,
        downloadManager: DownloadManager,
        expectedDownloadId: Long,
        targetFile: File,
        onError: ((String) -> Unit)?
    ) {
        unregisterActiveDownloadReceiver(appContext)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val completedId = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
                if (completedId != expectedDownloadId) return

                unregisterActiveDownloadReceiver(appContext)

                val query = DownloadManager.Query().setFilterById(expectedDownloadId)
                var isSuccess = false
                downloadManager.query(query)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                        if (statusIdx >= 0) {
                            isSuccess = cursor.getInt(statusIdx) == DownloadManager.STATUS_SUCCESSFUL
                        }
                    }
                }

                if (isSuccess && targetFile.exists() && targetFile.length() > 0L) {
                    val launched = triggerApkInstall(appContext, targetFile)
                    if (!launched) {
                        postToMain {
                            onError?.invoke(appContext.getString(R.string.update_install_failed))
                        }
                    }
                } else {
                    postToMain {
                        onError?.invoke(appContext.getString(R.string.update_download_failed))
                    }
                }
            }
        }

        activeDownloadReceiver = receiver
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED
        )

        // Mencegah memory leak bila unduhan dibatalkan manual oleh user dari notifikasi sistem
        val timeoutCleanup = Runnable {
            unregisterActiveDownloadReceiver(appContext)
        }
        activeReceiverCleanupRunnable = timeoutCleanup
        mainHandler.postDelayed(timeoutCleanup, RECEIVER_TIMEOUT_MS)
    }

    private fun downloadViaHttpFallback(
        appContext: Context,
        apkUrl: String,
        onDownloadStarted: (() -> Unit)?,
        onError: ((String) -> Unit)?
    ) {
        postToMain { onDownloadStarted?.invoke() }

        ioScope.launch {
            var connection: HttpURLConnection? = null
            try {
                val targetFile = File(appContext.cacheDir, APK_FILE_NAME)
                if (targetFile.exists()) {
                    targetFile.delete()
                }

                connection = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                }

                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    postToMain {
                        onError?.invoke(appContext.getString(R.string.update_download_failed))
                    }
                    return@launch
                }

                connection.inputStream.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        input.copyTo(output, bufferSize = 8_192)
                        output.flush()
                    }
                }

                if (targetFile.exists() && targetFile.length() > 0L) {
                    postToMain {
                        val launched = triggerApkInstall(appContext, targetFile)
                        if (!launched) {
                            onError?.invoke(appContext.getString(R.string.update_install_failed))
                        }
                    }
                } else {
                    postToMain {
                        onError?.invoke(appContext.getString(R.string.update_download_failed))
                    }
                }
            } catch (_: Throwable) {
                postToMain {
                    onError?.invoke(appContext.getString(R.string.update_download_failed))
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    /**
     * Memeriksa izin `canRequestPackageInstalls()` pada Android 8.0+ (API 26+), lalu memicu Intent
     * `ACTION_VIEW` resmi Android menggunakan `FileProvider.getUriForFile` dengan MIME
     * `application/vnd.android.package-archive` dan `FLAG_GRANT_READ_URI_PERMISSION`.
     */
    fun triggerApkInstall(context: Context, apkFile: File): Boolean {
        return try {
            val appContext = context.applicationContext

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !appContext.packageManager.canRequestPackageInstalls()
            ) {
                savePendingApkPath(appContext, apkFile.absolutePath)
                postToMain {
                    Toast.makeText(
                        appContext,
                        R.string.update_permission_required,
                        Toast.LENGTH_LONG
                    ).show()
                }
                val permissionIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${appContext.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(permissionIntent)
                return true
            }

            clearPendingApkPath(appContext)
            val authority = "${appContext.packageName}.fileprovider"
            val apkUri = FileProvider.getUriForFile(appContext, authority, apkFile)

            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, APK_MIME_TYPE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(installIntent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun isSafeHttpsUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val trimmed = rawUrl.trim()
        return trimmed.startsWith("https://", ignoreCase = true) &&
            !UrlClassifier.isDangerousExternalUrl(trimmed)
    }

    private fun postToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
