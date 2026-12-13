/* Copyright (c) 2026 SiBelajar Tech. All rights reserved. */
package com.sibelajar.safebrowser.utils

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Penyimpanan aman di SharedPreferences untuk Portal Sekolah Utama yang tersimpan
 * serta daftar riwayat tautan ujian (SiBelajar, Google Form, & CBT Web) terakhir.
 */
object PortalHistoryStore {

    private const val PREFS_NAME = "safesibelajar_portal_history"
    private const val KEY_SAVED_PORTAL_URL = "saved_portal_url"
    private const val KEY_HISTORY_JSON = "exam_history_json"
    private const val MAX_HISTORY_ITEMS = 12

    data class HistoryEntry(
        val url: String,
        val label: String,
        val mode: UrlClassifier.ExamMode,
        val lastOpenedAt: Long
    )

    /**
     * Menormalkan input URL manual siswa:
     * - Menambahkan prefix `https://` otomatis jika siswa lupa menulis protokol.
     * - Menolak skema tidak aman (`javascript:`, `intent:`, `file:`, `tel:`, `data:`, dll.).
     */
    fun normalizeUserInputUrl(rawInput: String?): String? {
        val trimmed = rawInput?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) {
            return null
        }

        val lower = trimmed.lowercase(Locale.US)
        val candidate = when {
            lower.startsWith("https://") || lower.startsWith("http://") -> trimmed
            // Jika ada skema eksplisit selain http/https (misal javascript:, intent:, file:, tel:), tolak!
            Regex("^[a-z][a-z0-9+.-]*:", RegexOption.IGNORE_CASE).containsMatchIn(trimmed) -> {
                return null
            }
            else -> "https://$trimmed"
        }

        if (UrlClassifier.isDangerousExternalUrl(candidate)) {
            return null
        }

        val uri = try {
            Uri.parse(candidate)
        } catch (_: Throwable) {
            return null
        }

        val host = uri.host?.lowercase(Locale.US).orEmpty()
        val isValidHost = host.isNotEmpty() && (host.contains('.') || host == "localhost")
        return if (isValidHost) candidate else null
    }

    /**
     * Menggabungkan URL portal sekolah tersimpan dengan parameter `?examId=<contentId>` (atau `&examId=`).
     */
    fun buildPortalExamUrl(portalUrl: String, examId: String): String {
        val cleanPortal = portalUrl.trim()
        val encodedId = Uri.encode(examId.trim())
        val separator = if (cleanPortal.contains("?")) "&" else "?"
        return "$cleanPortal${separator}examId=$encodedId"
    }

    fun getSavedPortalUrl(context: Context): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_SAVED_PORTAL_URL, null)?.trim()
        return saved?.takeIf { it.isNotEmpty() && !UrlClassifier.isDangerousExternalUrl(it) }
    }

    fun savePortalUrl(context: Context, portalUrl: String) {
        val normalized = normalizeUserInputUrl(portalUrl) ?: return
        val originUrl = extractPortalBaseUrl(normalized)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_SAVED_PORTAL_URL, originUrl).apply()
    }

    fun clearSavedPortalUrl(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_SAVED_PORTAL_URL).apply()
    }

    /**
     * Mencatat URL ujian ke riwayat lokal (tanpa duplikasi, terbaru di atas).
     * Mendukung domain White-Label sekolah (misal `ujian.sman1.sch.id`): jika bukan Google Form
     * dan ditandai sebagai portal utama (misal dari Scan QR portal sekolah), otomatis disimpan
     * sebagai Portal Tersimpan dan dikenali sebagai mode SIBELAJAR.
     */
    fun recordExamUrl(
        context: Context,
        rawUrl: String,
        saveAsPrimaryPortal: Boolean = false
    ): String? {
        val normalized = normalizeUserInputUrl(rawUrl) ?: return null
        val savedPortalBefore = getSavedPortalUrl(context)
        val baseClassification = UrlClassifier.classifyUrl(
            url = normalized,
            savedPortalUrl = savedPortalBefore,
            isKnownSchoolPortal = saveAsPrimaryPortal
        )

        val shouldPersistPortal =
            baseClassification != UrlClassifier.ExamMode.GOOGLE_FORM &&
                (saveAsPrimaryPortal || baseClassification == UrlClassifier.ExamMode.SIBELAJAR)

        if (shouldPersistPortal) {
            savePortalUrl(context, normalized)
        }

        val finalMode = if (shouldPersistPortal) {
            UrlClassifier.ExamMode.SIBELAJAR
        } else {
            baseClassification
        }

        val current = getHistory(context).toMutableList()
        current.removeAll { it.url.equals(normalized, ignoreCase = true) }

        val label = deriveDisplayLabel(normalized, finalMode)
        current.add(
            0,
            HistoryEntry(
                url = normalized,
                label = label,
                mode = finalMode,
                lastOpenedAt = System.currentTimeMillis()
            )
        )

        val trimmedList = current.take(MAX_HISTORY_ITEMS)
        persistHistory(context, trimmedList)
        return normalized
    }

    fun getHistory(context: Context): List<HistoryEntry> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawJson = prefs.getString(KEY_HISTORY_JSON, null) ?: return emptyList()

        return try {
            val array = JSONArray(rawJson)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val url = obj.optString("url").trim()
                    if (url.isEmpty() || UrlClassifier.isDangerousExternalUrl(url)) continue
                    val label = obj.optString("label").ifBlank { url }
                    val modeName = obj.optString("mode")
                    val mode = runCatching { UrlClassifier.ExamMode.valueOf(modeName) }
                        .getOrElse { UrlClassifier.classifyUrl(url) }
                    val lastOpenedAt = obj.optLong("lastOpenedAt", 0L)
                    add(HistoryEntry(url = url, label = label, mode = mode, lastOpenedAt = lastOpenedAt))
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun removeHistoryEntry(context: Context, url: String) {
        val updated = getHistory(context).filterNot { it.url.equals(url, ignoreCase = true) }
        persistHistory(context, updated)
    }

    private fun persistHistory(context: Context, items: List<HistoryEntry>) {
        val array = JSONArray()
        for (entry in items) {
            val obj = JSONObject().apply {
                put("url", entry.url)
                put("label", entry.label)
                put("mode", entry.mode.name)
                put("lastOpenedAt", entry.lastOpenedAt)
            }
            array.put(obj)
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_HISTORY_JSON, array.toString()).apply()
    }

    private fun extractPortalBaseUrl(url: String): String {
        val uri = Uri.parse(url)
        val scheme = uri.scheme ?: "https"
        val host = uri.host ?: return url
        val portPart = if (uri.port != -1 && uri.port != 80 && uri.port != 443) ":${uri.port}" else ""
        return "$scheme://$host$portPart"
    }

    private fun deriveDisplayLabel(url: String, mode: UrlClassifier.ExamMode): String {
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
        return when (mode) {
            UrlClassifier.ExamMode.SIBELAJAR -> if (host.isNotEmpty()) "Portal SiBelajar · $host" else "Portal SiBelajar"
            UrlClassifier.ExamMode.GOOGLE_FORM -> "Google Form Ujian"
            UrlClassifier.ExamMode.GENERIC_WEB -> if (host.isNotEmpty()) host else "Tautan CBT"
        }
    }
}
