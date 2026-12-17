/* Copyright (c) 2026 SiBelajar Tech. All rights reserved. */
package com.sibelajar.safebrowser.utils

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pengelola penyimpanan & verifikasi PIN Pengawas 2 Lapis Multi-Sekolah:
 * 1. PIN lokal perangkat (default "2026" hanya aktif bila portal sekolah belum tersinkronisasi;
 *    otomatis dinonaktifkan begitu portal sekolah mengirim pinHash / schoolScope agar tidak bocor).
 * 2. Lapis 1 — Synced School PIN Hash (`SIBELAJAR_PIN_SYNC_V1:<pin>`) & `schoolScope` terisolasi per portal host.
 * 3. Lapis 2 — PIN Darurat Harian 6 digit unik per sekolah (`SIBELAJAR_SAFE_DAILY_V1:<scope>:<yyyy-MM-dd>`).
 */
object PinSecurityHelper {

    private const val PREFS_NAME = "safesibelajar_supervisor_pin"
    private const val KEY_PIN_HASH = "supervisor_pin_hash"
    private const val KEY_PIN_SALT = "supervisor_pin_salt"
    private const val KEY_LOCAL_PIN_CUSTOMIZED = "supervisor_pin_customized"
    private const val KEY_SYNC_HASH_PREFIX = "synced_pin_hash_"
    private const val KEY_SYNC_SCOPE_PREFIX = "synced_school_scope_"

    private const val SYNC_PIN_PREFIX = "SIBELAJAR_PIN_SYNC_V1:"
    private const val DAILY_PIN_PREFIX = "SIBELAJAR_SAFE_DAILY_V1:"
    private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")

    const val DEFAULT_SUPERVISOR_PIN = "2026"
    const val MIN_PIN_LENGTH = 4

    // Progressive Delay offline yang manusiawi (anti-bot tanpa menyulitkan pengawas):
    // Salah 3x -> jeda 5 detik, Salah 5x -> jeda 15 detik.
    const val FIRST_COOLDOWN_THRESHOLD = 3
    const val FIRST_COOLDOWN_MS = 5_000L
    const val SECOND_COOLDOWN_THRESHOLD = 5
    const val SECOND_COOLDOWN_MS = 15_000L

    private var consecutiveFailedAttempts: Int = 0
    private var cooldownUntilElapsedMs: Long = 0L

    /**
     * Mengembalikan sisa waktu jeda PIN dalam detik (0 jika siap dicoba kembali).
     * Memakai `SystemClock.elapsedRealtime()` agar tidak terpengaruh perubahan jam sistem.
     */
    @Synchronized
    fun getRemainingCooldownSeconds(): Int {
        val remainingMs = cooldownUntilElapsedMs - SystemClock.elapsedRealtime()
        if (remainingMs <= 0L) {
            cooldownUntilElapsedMs = 0L
            return 0
        }
        return ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
    }

    /**
     * Mencatat kegagalan input PIN dan menerapkan jeda bertingkat (3x = 5 dtk, 5x = 15 dtk).
     * Mengembalikan durasi jeda dalam detik (0 jika belum mencapai ambang jeda).
     */
    @Synchronized
    fun recordFailedPinAttempt(): Int {
        consecutiveFailedAttempts += 1
        val delayMs = when {
            consecutiveFailedAttempts >= SECOND_COOLDOWN_THRESHOLD -> SECOND_COOLDOWN_MS
            consecutiveFailedAttempts >= FIRST_COOLDOWN_THRESHOLD -> FIRST_COOLDOWN_MS
            else -> 0L
        }
        if (delayMs > 0L) {
            cooldownUntilElapsedMs = SystemClock.elapsedRealtime() + delayMs
            return (delayMs / 1000L).toInt()
        }
        return 0
    }

    /**
     * Mereset penghitung gagal dan jeda cooldown saat verifikasi PIN berhasil.
     */
    @Synchronized
    fun resetPinCooldown() {
        consecutiveFailedAttempts = 0
        cooldownUntilElapsedMs = 0L
    }

    /**
     * Mengekstrak host portal lowercase dari URL aktif.
     */
    fun extractPortalHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val host = runCatching { Uri.parse(url.trim()).host }.getOrNull()
        return normalizePortalHost(host)
    }

    /**
     * Menormalkan host portal untuk kunci penyimpanan SharedPreferences yang terisolasi per sekolah.
     */
    fun normalizePortalHost(portalHost: String?): String? {
        val cleaned = portalHost
            ?.trim()
            ?.lowercase(Locale.US)
            ?.replace(Regex("[^a-z0-9._-]"), "")
            .orEmpty()
        return cleaned.ifEmpty { null }
    }

    /**
     * Menyimpan konfigurasi sinkronisasi pengawas dari portal sekolah secara terisolasi per portal host.
     * - `pinHashHex` valid 64-char hex lowercase -> simpan hash sekolah; `""` -> hapus hash sekolah.
     * - `schoolScope` tidak kosong -> bersihkan ke lowercase alphanumeric/dash & simpan untuk host tersebut.
     */
    fun saveSyncedSchoolConfig(
        context: Context,
        portalHost: String?,
        pinHashHex: String?,
        schoolScope: String? = null
    ) {
        val normalizedHost = normalizePortalHost(portalHost) ?: return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        var hasChanges = false

        if (pinHashHex != null) {
            val trimmedHash = pinHashHex.trim()
            val hashKey = "$KEY_SYNC_HASH_PREFIX$normalizedHost"
            if (trimmedHash.isEmpty()) {
                editor.remove(hashKey)
                hasChanges = true
            } else if (HEX_64_REGEX.matches(trimmedHash)) {
                editor.putString(hashKey, trimmedHash)
                hasChanges = true
            }
        }

        val cleanedScope = schoolScope
            ?.trim()
            ?.lowercase(Locale.US)
            ?.replace(Regex("[^a-z0-9-]"), "")
            .orEmpty()
        if (cleanedScope.isNotEmpty()) {
            editor.putString("$KEY_SYNC_SCOPE_PREFIX$normalizedHost", cleanedScope)
            hasChanges = true
        }

        if (hasChanges) {
            editor.apply()
        }
    }

    /**
     * Menghitung PIN Darurat Harian 6-digit unik per sekolah untuk tanggal `yyyy-MM-dd`.
     */
    fun computeDailyEmergencyPin(yyyyMmDd: String, schoolScope: String = ""): String {
        val cleanDate = yyyyMmDd.trim()
        val cleanScope = schoolScope.trim().lowercase(Locale.US)
        val input = if (cleanScope.isEmpty()) {
            "$DAILY_PIN_PREFIX$cleanDate"
        } else {
            "$DAILY_PIN_PREFIX$cleanScope:$cleanDate"
        }

        val hashBytes = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))

        val unsigned32 = ((hashBytes[0].toLong() and 0xFFL) shl 24) or
            ((hashBytes[1].toLong() and 0xFFL) shl 16) or
            ((hashBytes[2].toLong() and 0xFFL) shl 8) or
            (hashBytes[3].toLong() and 0xFFL)
        val sixDigits = unsigned32 % 1_000_000L
        return String.format(Locale.US, "%06d", sixDigits)
    }

    /**
     * Memeriksa apakah host portal sekolah sudah memiliki konfigurasi sinkronisasi (pinHash atau schoolScope)
     * sehingga PIN bawaan pabrik "2026" dinonaktifkan otomatis untuk mencegah kebocoran siswa.
     */
    fun hasSyncedSchoolConfig(
        context: Context,
        portalHost: String?,
        examMode: UrlClassifier.ExamMode = UrlClassifier.ExamMode.GENERIC_WEB
    ): Boolean {
        if (examMode == UrlClassifier.ExamMode.GOOGLE_FORM) return false
        val normalizedHost = normalizePortalHost(portalHost) ?: return false
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val hasHash = !prefs.getString("$KEY_SYNC_HASH_PREFIX$normalizedHost", null).isNullOrEmpty()
        val hasScope = !prefs.getString("$KEY_SYNC_SCOPE_PREFIX$normalizedHost", null).isNullOrEmpty()
        return hasHash || hasScope
    }

    /**
     * Memverifikasi PIN Pengawas terhadap:
     * 1. PIN lokal perangkat (PIN bawaan "2026" otomatis ditolak bila portal sekolah sudah tersinkron
     *    dan pengawas belum mengubah PIN lokal secara manual), ATAU
     * 2. Synced School PIN Hash milik `portalHost` (`SHA-256("SIBELAJAR_PIN_SYNC_V1:" + inputPin)`), ATAU
     * 3. PIN Darurat Harian tanggal lokal hari ini sesuai `schoolScope` host (atau scope `""` bila tanpa scope/Google Form).
     */
    fun verifyPin(
        context: Context,
        inputPin: String,
        portalHost: String? = null,
        examMode: UrlClassifier.ExamMode = UrlClassifier.ExamMode.GENERIC_WEB
    ): Boolean {
        if (getRemainingCooldownSeconds() > 0) return false
        val candidate = inputPin.trim()
        if (candidate.length < MIN_PIN_LENGTH) return false

        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        ensureDefaultPinInitialized(prefs)

        val normalizedHost = normalizePortalHost(portalHost)
        val storedSyncedHash = if (normalizedHost != null && examMode != UrlClassifier.ExamMode.GOOGLE_FORM) {
            prefs.getString("$KEY_SYNC_HASH_PREFIX$normalizedHost", null)
        } else {
            null
        }
        val storedSyncedScope = if (normalizedHost != null && examMode != UrlClassifier.ExamMode.GOOGLE_FORM) {
            prefs.getString("$KEY_SYNC_SCOPE_PREFIX$normalizedHost", null)?.trim().orEmpty()
        } else {
            ""
        }
        val isSchoolSynced = !storedSyncedHash.isNullOrEmpty() || storedSyncedScope.isNotEmpty()
        val isLocalPinCustomized = prefs.getBoolean(KEY_LOCAL_PIN_CUSTOMIZED, false)

        // 1. Cek PIN lokal perangkat (lewati PIN bawaan "2026" jika sekolah sudah tersinkronisasi)
        if (!isSchoolSynced || isLocalPinCustomized) {
            val storedSalt = prefs.getString(KEY_PIN_SALT, null)
            val storedLocalHash = prefs.getString(KEY_PIN_HASH, null)
            if (!storedSalt.isNullOrEmpty() && !storedLocalHash.isNullOrEmpty()) {
                val computedLocalHash = hashPinWithSalt(candidate, storedSalt)
                if (constantTimeEquals(storedLocalHash, computedLocalHash)) {
                    return true
                }
            }
        }

        // 2. Cek Synced School PIN Hash terisolasi per portal host (kecuali Google Form)
        if (!storedSyncedHash.isNullOrEmpty() && HEX_64_REGEX.matches(storedSyncedHash)) {
            val computedSyncedHash = sha256Hex("$SYNC_PIN_PREFIX$candidate")
            if (constantTimeEquals(storedSyncedHash, computedSyncedHash)) {
                return true
            }
        }

        // 3. Cek PIN Darurat Harian 6 digit sesuai tanggal lokal hari ini
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val expectedDailyPin = computeDailyEmergencyPin(today, storedSyncedScope)
        return constantTimeEquals(expectedDailyPin, candidate)
    }

    /**
     * Memperbarui PIN Pengawas lokal perangkat dengan salt baru & hash SHA-256.
     * Wajib minimal 4 digit angka.
     */
    fun updatePin(context: Context, newPin: String): Boolean {
        val sanitized = newPin.trim()
        if (sanitized.length < MIN_PIN_LENGTH || !sanitized.all { it.isDigit() }) {
            return false
        }

        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val freshSalt = generateRandomSalt()
        val freshHash = hashPinWithSalt(sanitized, freshSalt)

        prefs.edit()
            .putString(KEY_PIN_SALT, freshSalt)
            .putString(KEY_PIN_HASH, freshHash)
            .putBoolean(KEY_LOCAL_PIN_CUSTOMIZED, true)
            .apply()
        return true
    }

    /**
     * Menghitung hash SHA-256 (hex lowercase) dari kombinasi salt + PIN.
     */
    fun hashPinWithSalt(pin: String, salt: String): String {
        return sha256Hex("$salt:$pin")
    }

    private fun sha256Hex(rawInput: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hashBytes = digest.digest(rawInput.toByteArray(StandardCharsets.UTF_8))
        return buildString(hashBytes.size * 2) {
            for (b in hashBytes) {
                append(String.format(Locale.US, "%02x", b))
            }
        }
    }

    private fun constantTimeEquals(expected: String, actual: String): Boolean {
        return MessageDigest.isEqual(
            expected.toByteArray(StandardCharsets.UTF_8),
            actual.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private fun ensureDefaultPinInitialized(prefs: android.content.SharedPreferences) {
        if (!prefs.contains(KEY_PIN_HASH) || !prefs.contains(KEY_PIN_SALT)) {
            val initialSalt = generateRandomSalt()
            val initialHash = hashPinWithSalt(DEFAULT_SUPERVISOR_PIN, initialSalt)
            prefs.edit()
                .putString(KEY_PIN_SALT, initialSalt)
                .putString(KEY_PIN_HASH, initialHash)
                .putBoolean(KEY_LOCAL_PIN_CUSTOMIZED, false)
                .apply()
        }
    }

    private fun generateRandomSalt(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }
}
