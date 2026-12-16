# SafeSiBelajar — Pendamping Ujian Aman BYOD (Android Native)

SafeSiBelajar adalah aplikasi Android Native (Kotlin) resmi untuk mengunci fokus ujian siswa pada perangkat pribadi (BYOD) tanpa MDM, tanpa Device Owner, dan ramah privasi (kepatuhan UU PDP).

## Informasi Rilis
- **Versi**: v1.0.2 (Build Code: 3)
- **Kompatibilitas**: Android 8.0 (API 26) hingga Android 14+ (API 34)
- **Ukuran APK**: ~3 MB (R8 Minified)

## Fitur Utama
1. **Zen Academic Kiosk**: Hero Card QR Scanner 56dp (gradasi Emerald-Gold), Zero-Scroll, dan menu rahasia PIN Pengawas.
2. **Kiosk Security Engine**: Screen Pinning BYOD, Anti-Sleep (), Anti-Screenshot (), dan Anti-Overlay ().
3. **Dual-Engine WebView**: Dukungan portal ujian SiBelajar dan Google Form dengan IndexedDB/Cookies persisten tanpa hapus cache.
4. **Offline Recovery**: Overlay ramah siswa saat koneksi terputus sesaat dengan auto-retry setiap 3 detik.
5. **Menu Darurat & Wi-Fi Pengawas**: Panel darurat penggantian Wi-Fi / Hotspot tanpa memicu pelanggaran palsu, dilengkapi PIN Pengawas 2 lapis multi-sekolah (SHA-256 + PIN Darurat Harian).
6. **In-App Direct Auto-Update**: Pengecekan pembaruan APK senyap dan aman via Android FileProvider.

## Cara Membuka di Android Studio
1. Buka **Android Studio** (Jellyfish / Ladybug / Meerkat).
2. Pilih **File → Open**, arahkan ke folder repositori ini.
3. Tunggu **Gradle Sync** selesai.
4. Pilih **Build → Build Bundle(s) / APK(s) → Build APK(s)** atau jalankan .

Untuk panduan lengkap, lihat [BUILD_APK_GUIDE.md](BUILD_APK_GUIDE.md).

---
*Copyright (c) 2026 SiBelajar Tech. All rights reserved.*
