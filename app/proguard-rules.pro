# SafeSiBelajar R8 / ProGuard Release Rules (Target APK ~3 MB)

# 1. Preserve WebView @JavascriptInterface & SafeBrowserBridge contract
-keepattributes *Annotation*,JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.sibelajar.safebrowser.bridge.SafeBrowserBridge { *; }
-keep class com.sibelajar.safebrowser.bridge.SafeBrowserBridge$* { *; }

# 2. Preserve BuildConfig constants (APP_BRAND_NAME, VERSION_NAME, BRAND_CODE, DEEP_LINK_*)
-keep class com.sibelajar.safebrowser.BuildConfig { *; }

# 3. Preserve ZXing Android Embedded (100% offline QR scanner) & camera reflection classes
-keep class com.journeyapps.barcodescanner.** { *; }
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
-dontwarn com.journeyapps.barcodescanner.**

# 4. Preserve ViewBinding inflate/bind methods
-keepclassmembers class * implements androidx.viewbinding.ViewBinding {
    public static *** inflate(...);
    public static *** bind(...);
}

# 5. Preserve core Kiosk, Security & Activity lifecycle classes from aggressive R8 stripping
-keep class com.sibelajar.safebrowser.core.KioskSecurityManager { *; }
-keep class com.sibelajar.safebrowser.core.BatteryStateReceiver { *; }
-keep class com.sibelajar.safebrowser.ui.BaseExamActivity { *; }
-keep class com.sibelajar.safebrowser.utils.PinSecurityHelper { *; }
-keep class com.sibelajar.safebrowser.utils.AppUpdateChecker { *; }
-keep class com.sibelajar.safebrowser.utils.AppUpdateChecker$* { *; }

# 6. Strip verbose debug logs in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
