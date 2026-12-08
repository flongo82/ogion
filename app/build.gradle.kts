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

// The sazed bot, the only chat Ogion can write to: name and numeric ID in secrets/
// (outside git), pinned into the app at build time. Without the file the app looks for no
// bot and sends nothing.
val sazedBotProps = Properties().apply {
    rootProject.file("secrets/sazed-bot.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val sazedBotUsername: String = sazedBotProps.getProperty("username", "").trim().removePrefix("@").also {
    require(Regex("[A-Za-z0-9_]{0,32}").matches(it)) { "secrets/sazed-bot.properties: invalid bot name" }
}
val sazedBotId: Long = sazedBotProps.getProperty("id", "0").trim().toLongOrNull()
    ?: error("secrets/sazed-bot.properties: the bot ID must be a number")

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

        buildConfigField("String", "SAZED_BOT_USERNAME", "\"$sazedBotUsername\"")
        buildConfigField("long", "SAZED_BOT_ID", "${sazedBotId}L")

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
        buildConfig = true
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
