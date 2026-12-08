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

// Home Assistant, for Bartimaeus and for any agent inside HA: address, long-lived token of
// the user who speaks, pipeline (empty: HA's preferred one) and language of the replies read
// out by the phone. It lives in secrets/ (outside git) and the build pins it into the app,
// token included: the APK must not be given to anyone. Without the file Bartimaeus stays
// "not connected".
val haProps = Properties().apply {
    rootProject.file("secrets/home-assistant.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun haProperty(name: String, default: String, valid: Regex): String =
    haProps.getProperty(name, default).trim().also {
        require(valid.matches(it)) { "secrets/home-assistant.properties: invalid value for $name" }
    }
val haUrl = haProperty("url", "", Regex("(https?://[A-Za-z0-9.:\\[\\]_-]+/?)?")).removeSuffix("/")
val haToken = haProperty("token", "", Regex("[A-Za-z0-9._-]*"))
val haPipeline = haProperty("pipeline", "", Regex("[A-Za-z0-9_-]*"))
val haLanguage = haProperty("language", "it", Regex("[a-z]{2}(-[A-Z]{2})?"))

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
        buildConfigField("String", "HA_URL", "\"$haUrl\"")
        buildConfigField("String", "HA_TOKEN", "\"$haToken\"")
        buildConfigField("String", "HA_PIPELINE", "\"$haPipeline\"")
        buildConfigField("String", "HA_LANGUAGE", "\"$haLanguage\"")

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
    // WebSocket to Home Assistant (Apache 2.0).
    implementation(libs.okhttp)
    // Already in the app with Compose: here for the agent adapters.
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    // In tests Android's org.json does not work (public domain).
    testImplementation(libs.org.json)
}
