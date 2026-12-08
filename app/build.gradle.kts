import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

// Fixed signing key, in secrets/ (outside git): created by dev/sign.sh.
// With the same key, updates keep the app's data, Telegram login included.
val keystoreFile = rootProject.file("secrets/ogion.jks")
val keystoreProps = Properties().apply {
    rootProject.file("secrets/firma.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "io.github.flongo82.ogion"
    // API 37.2: the Compose 1.13 libraries require at least 37.1. It does not change the app's
    // behavior, which comes from targetSdk.
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "io.github.flongo82.ogion"
        minSdk = 29 // Android 10: first with Opus encoding and OGG built in
        targetSdk = 36 // Android 16, the phone's version
        versionCode = 4
        versionName = "0.4.0"

        // Only the phone's architecture: Vosk, JNA and TDLib native libraries are heavy.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        create("ogion") {
            storeFile = keystoreFile
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        getByName("debug") {
            if (keystoreFile.exists()) signingConfig = signingConfigs.getByName("ogion")
        }
        getByName("release") {
            isMinifyEnabled = false
            if (keystoreFile.exists()) signingConfig = signingConfigs.getByName("ogion")
        }
    }

    // TDLib, built by dev/tdlib.sh (outside git): the native library and the Java classes.
    sourceSets {
        getByName("main") {
            java.srcDir("tdlib/java")
            jniLibs.srcDir("tdlib/libs")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.vosk.android)

    testImplementation(libs.junit)
}
