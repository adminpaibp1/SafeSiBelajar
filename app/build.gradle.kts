plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.sibelajar.safebrowser"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sibelajar.safebrowser"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "1.0.1"

        // Restrict packaged locales to Indonesian & English to keep APK ~3 MB
        resourceConfigurations += listOf("id", "en")

        buildConfigField("String", "APP_BRAND_NAME", "\"SafeSiBelajar\"")
        buildConfigField("String", "DEEP_LINK_SCHEME", "\"sibelajarsma\"")
        buildConfigField("String", "DEEP_LINK_HOST", "\"exam\"")
    }

    flavorDimensions += "brand"
    productFlavors {
        create("standard") {
            dimension = "brand"
            isDefault = true
            applicationId = "com.sibelajar.safebrowser"
            resValue("string", "app_name", "SafeSiBelajar")
            buildConfigField("String", "BRAND_CODE", "\"standard\"")
            buildConfigField("String", "BRAND_TAGLINE", "\"Pendamping Ujian Aman BYOD\"")
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*"
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
