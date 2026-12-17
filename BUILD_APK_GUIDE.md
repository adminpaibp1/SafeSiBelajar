# Panduan Build APK & White-Label — SafeSiBelajar

Panduan ringkas untuk membuka proyek Android Native **SafeSiBelajar** (`com.sibelajar.safebrowser`) di Android Studio, membangun APK **Debug** & **Release** (target ukuran ~3 MB), serta menyiapkan *Product Flavor* **White-Label** untuk sekolah pembeli baru.

---

## 1. Prasyarat Lingkungan

- **Android Studio**: Jellyfish (2023.3.1) atau lebih baru (disarankan Ladybug / Meerkat).
- **JDK**: Java 17 (sudah tersedia bawaan *Android Studio Embedded JDK*).
- **Android SDK**: `compileSdk = 34` (Android 14) & Android Build-Tools 34.x.
- **Koneksi Internet Awal**: Hanya untuk mengunduh dependensi Gradle saat *Sync* pertama (tanpa `libs.versions.toml` sehingga minim risiko galat katalog versi).

---

## 2. Membuka Proyek & Gradle Sync

1. Ekstrak arsip proyek (atau buka folder root yang berisi `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, dan folder `app/`).
2. Di Android Studio pilih **File → Open** lalu arahkan ke folder root proyek.
3. Tunggu proses **Gradle Sync** selesai otomatis hingga muncul status *BUILD SUCCESSFUL*.
4. Pastikan di **File → Settings → Build, Execution, Deployment → Build Tools → Gradle**, opsi **Gradle JDK** menggunakan **JDK 17**.

---

## 3. Build APK Debug (Uji Cepat di HP Siswa BYOD)

APK Debug menggunakan `applicationIdSuffix = ".debug"` sehingga dapat diinstal berdampingan dengan versi Release.

- **Via Android Studio**:
  1. Pilih **Build → Select Build Variant…** lalu pastikan varian aktif adalah `standardDebug`.
  2. Klik **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
  3. Hasil APK tersimpan di:
     `app/build/outputs/apk/standard/debug/app-standard-debug.apk`

- **Via Terminal**:
  ```bash
  ./gradlew assembleStandardDebug
  ```

---

## 4. Build APK Release (Siap Distribusi Sekolah — R8 ~3 MB)

Build Release mengaktifkan `isMinifyEnabled = true` dan `isShrinkResources = true` dengan aturan R8/ProGuard di `app/proguard-rules.pro` yang secara eksplisit menjaga:
- `@JavascriptInterface` & `SafeBrowserBridge` (agar JS Bridge ujian tidak rusak),
- `BuildConfig`, `ViewBinding`, `KioskSecurityManager`, `PinSecurityHelper`, serta
- `com.journeyapps.barcodescanner.**` & `com.google.zxing.**` (pemindai QR 100% offline).

### Langkah Generate Signed APK Release:
1. Di Android Studio pilih **Build → Generate Signed Bundle / APK…**.
2. Pilih **APK**, klik **Next**.
3. Pilih **Create new…** (jika belum punya keystore) atau pilih file `.jks` sekolah/vendor Anda, lalu isi password keystore & alias key.
4. Pilih Build Variant **`standardRelease`**, lalu klik **Create**.
5. Hasil APK siap sebar tersimpan di:
   `app/build/outputs/apk/standard/release/app-standard-release.apk`

### Build Otomatis via GitHub Actions & `keystore.properties` (v1.0.3+):
- `app/build.gradle.kts` mendukung penandatanganan otomatis melalui file lokal `keystore.properties` (di-ignore Git) atau *GitHub Repository Secrets* (`SAFESIBELAJAR_KEYSTORE_BASE64`, `SAFESIBELAJAR_KEYSTORE_PASSWORD`, `SAFESIBELAJAR_KEY_ALIAS`, `SAFESIBELAJAR_KEY_PASSWORD`).
- **Penting untuk Auto-Update mulus**: Pastikan keempat secret Release Keystore permanen sudah terisi di GitHub Secrets sebelum merilis tag baru agar sertifikat tanda tangan APK konsisten antar-versi (pengguna dapat langsung memperbarui tanpa harus uninstall versi sebelumnya).
- Setiap push tag versi `v*` (misalnya `git tag v1.0.3 && git push origin v1.0.3`), workflow `.github/workflows/build-release-apk.yml` otomatis menjalankan `gradle assembleStandardRelease` dan melampirkan `SafeSiBelajar-v1.0.3.apk` ke GitHub Releases.

---

## 5. Kustomisasi White-Label (*Product Flavors*) untuk Sekolah Baru

SafeSiBelajar sudah menyiapkan `flavorDimensions += "brand"` di `app/build.gradle.kts`. Untuk membuat APK bermerk khusus sekolah pembeli baru tanpa menduplikasi kode sumber:

1. Buka `app/build.gradle.kts`, lalu tambahkan blok flavor baru di dalam `productFlavors { ... }`:
   ```kotlin
   create("sman1nusantara") {
       dimension = "brand"
       applicationId = "com.sibelajar.safebrowser.sman1nusantara"
       resValue("string", "app_name", "Ujian SMAN 1 Nusantara")
       buildConfigField("String", "BRAND_CODE", "\"sman1nusantara\"")
       buildConfigField("String", "BRAND_TAGLINE", "\"Portal Ujian Resmi SMAN 1 Nusantara\"")
   }
   ```
2. *(Opsional)* Untuk mengganti ikon atau palet warna khusus sekolah tersebut, buat folder:
   - `app/src/sman1nusantara/res/drawable/ic_launcher_safesibelajar.xml`
   - `app/src/sman1nusantara/res/values/colors.xml`
3. Lakukan **Sync Now**, lalu pilih varian **`sman1nusantaraRelease`** saat melakukan **Generate Signed APK** (atau jalankan `./gradlew assembleSman1nusantaraRelease`).

---

## 6. Checklist Uji Cepat Pasca-Build

1. **Verifikasi Deep-Link Lintas Jenjang via ADB** (`sibelajarsd://`, `sibelajarsmp://`, `sibelajarsma://`, `safesibelajar://`):
   ```bash
   adb shell am start -W -a android.intent.action.VIEW -d "sibelajarsmp://exam?id=UTS2026"
   ```
   - Jika portal belum tersimpan → muncul banner ramah meminta siswa memindai QR Portal Sekolah.
   - Jika portal sudah tersimpan → langsung masuk ke `ExamWebActivity` dengan `?tab=quiz&examId=UTS2026`.
2. **Uji QR Scanner & Senter**: Tekan **Scan QR Code Ujian**, setujui izin kamera, uji tombol **Nyalakan Senter**.
3. **Uji Rescue Gesture & PIN Pengawas**: Di dalam layar ujian, tahan tombol **Volume Bawah** lalu ketuk layar **5 kali dalam 4 detik**. Pada portal yang belum tersinkron PIN sekolah, gunakan PIN bawaan **`2026`** (otomatis dinonaktifkan begitu sekolah menyinkronkan `pinHash` / `schoolScope`), uji **Muat Ulang Aman** (jawaban IndexedDB tetap utuh) & **Keluar Aplikasi Secara Aman**.
4. **Uji Privasi UU PDP**: Buka **Privasi (UU PDP) & Hak Cipta** dan pastikan di *App Info* Android hanya terdapat izin `Internet`, `Kamera`, `Mikrofon (opsional khusus Setor Hafalan)`, dan `Anti-Overlay` (tanpa akses penyimpanan, kontak, atau lokasi).

---
*Copyright (c) 2026 SiBelajar Tech. All rights reserved.*
