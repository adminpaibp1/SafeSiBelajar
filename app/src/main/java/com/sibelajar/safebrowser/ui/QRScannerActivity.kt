/* Copyright (c) 2026 SiBelajar Tech. All rights reserved. */
package com.sibelajar.safebrowser.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import com.sibelajar.safebrowser.R
import com.sibelajar.safebrowser.databinding.ActivityQrScannerBinding

/**
 * Pemindai kamera QR Code instan 100% offline berbasis ZXing Android Embedded
 * tanpa Google Play Services, dilengkapi viewfinder Emerald-Gold modern, izin kamera runtime yang sopan,
 * dan tombol Senter (Flashlight) dinamis.
 */
class QRScannerActivity : AppCompatActivity(), DecoratedBarcodeView.TorchListener {

    companion object {
        const val EXTRA_SCANNED_CONTENT = "extra_scanned_content"

        fun createIntent(context: Context): Intent {
            return Intent(context, QRScannerActivity::class.java)
        }
    }

    private lateinit var binding: ActivityQrScannerBinding
    private var isTorchEnabled: Boolean = false
    private var hasFlashHardware: Boolean = false
    private var isScanCompleted: Boolean = false

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                showScannerUi()
                startSingleQrDecode()
            } else {
                val permanentlyDenied = !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                showPermissionRationaleUi(showSettingsButton = permanentlyDenied)
            }
        }

    private val singleQrCallback = BarcodeCallback { result: BarcodeResult ->
        val rawText = result.text?.trim().orEmpty()
        if (rawText.isEmpty() || isScanCompleted) return@BarcodeCallback

        isScanCompleted = true
        binding.barcodeScannerView.pause()
        val data = Intent().apply {
            putExtra(EXTRA_SCANNED_CONTENT, rawText)
        }
        setResult(RESULT_OK, data)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        binding = ActivityQrScannerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemBarInsets()
        hasFlashHardware = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)

        // Fokuskan decoder ke QR_CODE dan ganti laser merah bawaan ZXing dengan viewfinder Emerald-Gold modern
        binding.barcodeScannerView.barcodeView.decoderFactory =
            DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
        binding.barcodeScannerView.setStatusText("")
        runCatching {
            binding.barcodeScannerView.viewFinder.visibility = View.GONE
        }
        binding.barcodeScannerView.setTorchListener(this)

        setupButtons()
        checkCameraPermissionAndStart()
    }

    private fun applySystemBarInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.qrScannerRoot) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.qrTopOverlay.setPadding(
                binding.qrTopOverlay.paddingLeft,
                bars.top + dpToPx(12),
                binding.qrTopOverlay.paddingRight,
                dpToPx(14)
            )
            binding.qrBottomControls.setPadding(
                binding.qrBottomControls.paddingLeft,
                dpToPx(16),
                binding.qrBottomControls.paddingRight,
                bars.bottom + dpToPx(16)
            )
            insets
        }
    }

    private fun setupButtons() {
        binding.btnCloseScanner.setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }

        binding.btnPermissionCancel.setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }

        binding.btnRequestCameraPermission.setOnClickListener {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }

        binding.btnOpenAppSettings.setOnClickListener {
            val settingsIntent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
            startActivity(settingsIntent)
        }

        if (!hasFlashHardware) {
            binding.btnToggleFlash.alpha = 0.6f
        }

        binding.btnToggleFlash.setOnClickListener {
            if (!hasFlashHardware) {
                Toast.makeText(this, R.string.qr_flash_unavailable, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (isTorchEnabled) {
                binding.barcodeScannerView.setTorchOff()
            } else {
                binding.barcodeScannerView.setTorchOn()
            }
        }
    }

    private fun checkCameraPermissionAndStart() {
        if (hasCameraPermission()) {
            showScannerUi()
            startSingleQrDecode()
        } else {
            showPermissionRationaleUi(showSettingsButton = false)
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun showScannerUi() {
        binding.cameraPermissionCard.visibility = View.GONE
        binding.barcodeScannerView.visibility = View.VISIBLE
        binding.qrViewfinderOverlay.visibility = View.VISIBLE
        binding.qrTopOverlay.visibility = View.VISIBLE
        binding.qrBottomControls.visibility = View.VISIBLE
    }

    private fun showPermissionRationaleUi(showSettingsButton: Boolean) {
        binding.cameraPermissionCard.visibility = View.VISIBLE
        binding.qrViewfinderOverlay.visibility = View.GONE
        binding.btnOpenAppSettings.visibility = if (showSettingsButton) View.VISIBLE else View.GONE
    }

    private fun startSingleQrDecode() {
        isScanCompleted = false
        binding.barcodeScannerView.decodeSingle(singleQrCallback)
        binding.barcodeScannerView.resume()
    }

    override fun onTorchOn() {
        isTorchEnabled = true
        binding.btnToggleFlash.setText(R.string.qr_btn_flash_off)
        binding.btnToggleFlash.setIconResource(R.drawable.ic_flashlight_off)
        binding.btnToggleFlash.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, R.color.gold_accent_light))
        val darkInk = ContextCompat.getColor(this, R.color.slate_ink_light)
        binding.btnToggleFlash.setTextColor(darkInk)
        binding.btnToggleFlash.iconTint = ColorStateList.valueOf(darkInk)
    }

    override fun onTorchOff() {
        isTorchEnabled = false
        binding.btnToggleFlash.setText(R.string.qr_btn_flash_on)
        binding.btnToggleFlash.setIconResource(R.drawable.ic_flashlight_on)
        binding.btnToggleFlash.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, R.color.slate_surface_variant_dark))
        val whiteInk = ContextCompat.getColor(this, R.color.white)
        binding.btnToggleFlash.setTextColor(whiteInk)
        binding.btnToggleFlash.iconTint = ColorStateList.valueOf(whiteInk)
    }

    override fun onResume() {
        super.onResume()
        if (hasCameraPermission() && !isScanCompleted) {
            showScannerUi()
            binding.barcodeScannerView.decodeSingle(singleQrCallback)
            binding.barcodeScannerView.resume()
        }
    }

    override fun onPause() {
        super.onPause()
        if (isTorchEnabled) {
            binding.barcodeScannerView.setTorchOff()
        }
        binding.barcodeScannerView.pause()
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }
}
