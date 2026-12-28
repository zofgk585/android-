plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.sky.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sky.app"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("SKY_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("SKY_VERSION_NAME") ?: "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        create("skytest") {
            // Public test key so every CI build can update the previous one in
            // place. Replace with a private key before any real distribution.
            storeFile = rootProject.file("sky-test.keystore")
            storePassword = "skysky123"
            keyAlias = "sky"
            keyPassword = "skysky123"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("skytest")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("skytest")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures { compose = true }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        // libsky.so / libmihomo.so are executables, not JNI libraries: they must
        // be extracted to nativeLibraryDir so the app can exec them.
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += listOf("**/libsky.so", "**/libmihomo.so")
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // QR import: camera scanner + decoding from a picked image.
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")
}
