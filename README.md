# SafeSiBelajar — Pendamping Ujian Aman BYOD (Android Native)

SafeSiBelajar adalah aplikasi Android Native (Kotlin) resmi untuk mengunci fokus ujian siswa pada perangkat pribadi (BYOD) tanpa MDM, tanpa Device Owner, dan ramah privasi (kepatuhan UU PDP).

## Informasi Rilis
- **Versi**: v1.0.3 (Build Code: 4)
- **Kompatibilitas**: Android 8.0 (API 26) hingga Android 14+ (API 34)
- **Ukuran APK**: ~3 MB (R8 Minified)

## Fitur Utama
1. **Zen Academic Kiosk**: Hero Card QR Scanner 56dp (gradasi Emerald-Gold), Zero-Scroll, dan menu rahasia PIN Pengawas.
2. **Kiosk Security Engine**: Screen Pinning BYOD, Anti-Sleep (`FLAG_KEEP_SCREEN_ON`), Anti-Screenshot (`FLAG_SECURE`), dan Anti-Overlay (`HIDE_OVERLAY_WINDOWS`).
3. **Dual-Engine WebView & Dynamic Trust**: Dukungan portal ujian SiBelajar lintas jenjang (SD/SMP/SMA/White-Label) dan Google Form dengan Dynamic Trust Domain, IndexedDB/Cookies persisten, dan mixed content strict.
4. **Rural-First UX**: Jam Digital lokal (`TextClock` HH:mm) dan indikator status sinyal online/offline real-time pada Top Bar ramping 38dp bebas teks URL.
5. **Universal Screen Pinning Gate**: Tirai ramah wajib sematkan layar aktif di seluruh mode ujian (Portal Sekolah, Google Form, dan CBT Web) dengan opsi bantuan pengawas (ROM lama).
6. **PIN Pengawas Multi-Sekolah & Progressive Delay**: 2-Lapis keamanan (PIN lokal SHA-256 + salt, Synced School PIN Hash, dan PIN Darurat Harian 6-digit) dengan jeda bertingkat offline (salah 3x = 5 dtk, salah 5x = 15 dtk).
7. **Offline Recovery**: Overlay ramah siswa saat koneksi terputus sesaat dengan auto-retry setiap 3 detik tanpa menghapus jawaban di IndexedDB.
8. **Menu Darurat & Wi-Fi Pengawas**: Panel darurat penggantian Wi-Fi / Hotspot tanpa memicu pelanggaran palsu.
9. **In-App Direct Auto-Update**: Pengecekan pembaruan APK senyap dan pembaruan mandiri via Android FileProvider tanpa Play Store.

## Cara Membuka di Android Studio
1. Buka **Android Studio** (Jellyfish / Ladybug / Meerkat).
2. Pilih **File → Open**, arahkan ke folder repositori ini.
3. Tunggu **Gradle Sync** selesai.
4. Pilih **Build → Build Bundle(s) / APK(s) → Build APK(s)** atau jalankan .

Untuk panduan lengkap, lihat [BUILD_APK_GUIDE.md](BUILD_APK_GUIDE.md).

---
*Copyright (c) 2026 SiBelajar Tech. All rights reserved.*
