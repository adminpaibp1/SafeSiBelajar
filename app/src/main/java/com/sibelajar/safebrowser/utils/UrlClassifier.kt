/* Copyright (c) 2026 SiBelajar Tech. All rights reserved. */
package com.sibelajar.safebrowser.utils

import android.net.Uri
import java.util.Locale

/**
 * Klasifikasi URL ujian, deteksi penyelesaian Google Form, ekstraksi deep-link,
 * dan penjaga keamanan navigasi domain untuk SafeSiBelajar.
 */
object UrlClassifier {

    enum class ExamMode {
        SIBELAJAR,
        GOOGLE_FORM,
        GENERIC_WEB
    }

    data class DeepLinkPayload(
        val examId: String?,
        val targetUrl: String?
    )

    const val DEFAULT_SIBELAJAR_BASE_URL = "https://sibelajarsma.web.id"

    private val DANGEROUS_SCHEMES = setOf(
        "intent",
        "tel",
        "mailto",
        "sms",
        "smsto",
        "mms",
        "market",
        "file",
        "content",
        "javascript",
        "data",
        "blob",
        "geo",
        "whatsapp",
        "tg",
        "line"
    )

    private val GOOGLE_FORM_ALLOWED_HOSTS = setOf(
        "forms.gle",
        "docs.google.com",
        "accounts.google.com",
        "accounts.youtube.com",
        "myaccount.google.com",
        "gstatic.com",
        "googleusercontent.com"
    )

    private val AUTH_REDIRECT_HOSTS = setOf(
        "accounts.google.com",
        "accounts.youtube.com"
    )

    /**
     * Mengklasifikasikan URL ujian ke mode SIBELAJAR, GOOGLE_FORM, atau GENERIC_WEB.
     * Mendukung domain White-Label sekolah (misal `ujian.sman1.sch.id`) yang ditandai sebagai portal sekolah
     * atau cocok dengan portal sekolah tersimpan.
     */
    fun classifyUrl(
        url: String?,
        savedPortalUrl: String? = null,
        isKnownSchoolPortal: Boolean = false
    ): ExamMode {
        if (url.isNullOrBlank()) return ExamMode.GENERIC_WEB

        val uri = safeParseUri(url) ?: return ExamMode.GENERIC_WEB
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme == "sibelajarsma") {
            return ExamMode.SIBELAJAR
        }

        val host = uri.host?.lowercase(Locale.US).orEmpty()
        val path = uri.path?.lowercase(Locale.US).orEmpty()

        if (host == "forms.gle" || (host == "docs.google.com" && path.startsWith("/forms"))) {
            return ExamMode.GOOGLE_FORM
        }

        if (isSiBelajarHost(host) || isKnownSchoolPortal) {
            return ExamMode.SIBELAJAR
        }

        val savedHost = safeParseUri(savedPortalUrl)?.host?.lowercase(Locale.US).orEmpty()
        if (savedHost.isNotEmpty() && isSameOrSubdomain(host, savedHost)) {
            return ExamMode.SIBELAJAR
        }

        return ExamMode.GENERIC_WEB
    }

    /**
     * Mendeteksi apakah URL adalah server pengembangan lokal HTTP (`http://localhost` / `http://10.0.2.2`).
     * Hanya alamat ini yang diizinkan menggunakan mixed content untuk dev testing.
     */
    fun isLocalDevHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = safeParseUri(url) ?: return false
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        return scheme == "http" && (host == "localhost" || host == "10.0.2.2")
    }

    /**
     * Mendeteksi halaman konfirmasi pengiriman Google Form (`/formResponse`).
     */
    fun isGoogleFormSubmitted(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = safeParseUri(url) ?: return false
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        val path = uri.path?.lowercase(Locale.US).orEmpty()

        val isGoogleFormsHost = host == "docs.google.com" || host.endsWith(".docs.google.com")
        return isGoogleFormsHost && path.contains("/formresponse")
    }

    /**
     * Mengekstrak parameter deep-link `sibelajarsma://exam?id=...` atau `sibelajarsma://exam?url=...`.
     */
    fun extractDeepLink(
        uri: Uri?,
        fallbackPortalBaseUrl: String = DEFAULT_SIBELAJAR_BASE_URL
    ): DeepLinkPayload? {
        if (uri == null) return null
        val scheme = uri.scheme?.lowercase(Locale.US)
        val host = uri.host?.lowercase(Locale.US)
        if (scheme != "sibelajarsma" || host != "exam") {
            return null
        }

        val rawId = uri.getQueryParameter("id")?.trim()?.takeIf { it.isNotEmpty() }
        val rawUrl = uri.getQueryParameter("url")?.trim()?.takeIf { it.isNotEmpty() }

        val resolvedUrl = when {
            rawUrl != null && isHttpOrHttps(rawUrl) && !isDangerousExternalUrl(rawUrl) -> rawUrl
            rawId != null -> {
                val base = fallbackPortalBaseUrl.trimEnd('/')
                "$base/exam/${Uri.encode(rawId)}"
            }
            else -> null
        }

        return DeepLinkPayload(
            examId = rawId,
            targetUrl = resolvedUrl
        )
    }

    /**
     * Memblokir skema eksternal berbahaya seperti `intent://`, `tel:`, `market:`, dll.
     */
    fun isDangerousExternalUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return true
        val trimmed = url.trim()
        val uri = safeParseUri(trimmed) ?: return true
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return true

        if (scheme in DANGEROUS_SCHEMES) {
            return true
        }
        return scheme != "http" && scheme != "https"
    }

    /**
     * Memeriksa apakah navigasi target diizinkan tetap di dalam WebView ujian.
     */
    fun isAllowedNavigation(
        targetUrl: String?,
        initialExamUrl: String?,
        mode: ExamMode
    ): Boolean {
        if (isDangerousExternalUrl(targetUrl)) {
            return false
        }

        val targetUri = safeParseUri(targetUrl!!) ?: return false
        val targetHost = targetUri.host?.lowercase(Locale.US).orEmpty()
        if (targetHost.isEmpty()) return false

        val initialHost = safeParseUri(initialExamUrl)?.host?.lowercase(Locale.US).orEmpty()

        return when (mode) {
            ExamMode.GOOGLE_FORM -> {
                matchesAnyAllowedHost(targetHost, GOOGLE_FORM_ALLOWED_HOSTS) ||
                    (initialHost.isNotEmpty() && isSameOrSubdomain(targetHost, initialHost))
            }

            ExamMode.SIBELAJAR -> {
                isSiBelajarHost(targetHost) ||
                    (initialHost.isNotEmpty() && isSameOrSubdomain(targetHost, initialHost)) ||
                    targetHost.endsWith(".supabase.co") ||
                    matchesAnyAllowedHost(targetHost, AUTH_REDIRECT_HOSTS)
            }

            ExamMode.GENERIC_WEB -> {
                (initialHost.isNotEmpty() && isSameOrSubdomain(targetHost, initialHost)) ||
                    targetHost.endsWith(".supabase.co") ||
                    matchesAnyAllowedHost(targetHost, AUTH_REDIRECT_HOSTS)
            }
        }
    }

    /**
     * Validasi origin ketat untuk panggilan JS Bridge (`notifyExamFinished` / `notifyExamLocked`).
     * Hanya domain portal ujian aktif (termasuk domain White-Label sekolah) yang boleh membuka kunci Kiosk.
     */
    fun isAuthorizedPortalOrigin(
        activeUrl: String?,
        initialExamUrl: String?,
        mode: ExamMode
    ): Boolean {
        if (activeUrl.isNullOrBlank() || isDangerousExternalUrl(activeUrl)) {
            return false
        }

        val activeUri = safeParseUri(activeUrl) ?: return false
        val activeHost = activeUri.host?.lowercase(Locale.US).orEmpty()
        if (activeHost.isEmpty()) return false

        // Domain login pihak ketiga tidak boleh memicu buka kunci ujian
        if (matchesAnyAllowedHost(activeHost, AUTH_REDIRECT_HOSTS)) {
            return false
        }

        val initialUri = safeParseUri(initialExamUrl)
        val initialHost = initialUri?.host?.lowercase(Locale.US).orEmpty()

        return when (mode) {
            ExamMode.SIBELAJAR -> {
                isSiBelajarHost(activeHost) ||
                    (initialHost.isNotEmpty() && isSameOrSubdomain(activeHost, initialHost))
            }

            ExamMode.GOOGLE_FORM -> {
                activeHost == "docs.google.com" &&
                    activeUri.path?.lowercase(Locale.US).orEmpty().startsWith("/forms")
            }

            ExamMode.GENERIC_WEB -> {
                initialHost.isNotEmpty() && isSameOrSubdomain(activeHost, initialHost)
            }
        }
    }

    private fun isSiBelajarHost(host: String): Boolean {
        return host.contains("sibelajar")
    }

    private fun isHttpOrHttps(url: String): Boolean {
        val scheme = safeParseUri(url)?.scheme?.lowercase(Locale.US)
        return scheme == "http" || scheme == "https"
    }

    private fun isSameOrSubdomain(candidateHost: String, baseHost: String): Boolean {
        if (candidateHost == baseHost) return true
        val normalizedBase = baseHost.removePrefix("www.")
        val normalizedCandidate = candidateHost.removePrefix("www.")
        return normalizedCandidate == normalizedBase ||
            normalizedCandidate.endsWith(".$normalizedBase")
    }

    private fun matchesAnyAllowedHost(host: String, allowedSet: Set<String>): Boolean {
        return allowedSet.any { allowed ->
            host == allowed || host.endsWith(".$allowed")
        }
    }

    private fun safeParseUri(rawUrl: String?): Uri? {
        if (rawUrl.isNullOrBlank()) return null
        return try {
            Uri.parse(rawUrl.trim())
        } catch (_: Throwable) {
            null
        }
    }
}
