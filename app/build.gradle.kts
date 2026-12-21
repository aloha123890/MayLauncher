plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "vn.maylauncher.car"
    compileSdk = 34

    defaultConfig {
        applicationId = "vn.maylauncher.car"
        minSdk = 28
        targetSdk = 29
        versionCode = 1
        versionName = "1.0.0"

        // OTA & License endpoints (Phase 1 defaults; replace with your Cloudflare Worker domain)
        buildConfigField("String", "OTA_MANIFEST_URL", "\"https://ota.maylauncher.vn/api/v1/ota/check\"")
        buildConfigField("String", "LICENSE_API_URL", "\"https://ota.maylauncher.vn/api/v1/license/verify\"")
        buildConfigField("String", "DEFAULT_OTA_CHANNEL", "\"beta\"")
        buildConfigField("boolean", "PERSONAL_UNLOCK_MODE", "true")
    }

    flavorDimensions += "privilege"
    productFlavors {
        create("standard") {
            dimension = "privilege"
            buildConfigField("String", "FLAVOR_KEY", "\"standard\"")
            buildConfigField("boolean", "IS_SYSTEM_FLAVOR", "false")
        }
        create("system") {
            dimension = "privilege"
            buildConfigField("String", "FLAVOR_KEY", "\"system\"")
            buildConfigField("boolean", "IS_SYSTEM_FLAVOR", "true")
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Uses debug keystore by default if no release signing is configured locally.
            // GitHub Actions re-signs system flavor with AOSP platform key automatically.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
