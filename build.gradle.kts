// AGP 9 compiles Kotlin by itself; the Compose plugin brings the Kotlin Gradle
// Plugin to its own version (see gradle/libs.versions.toml).
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.compose.compiler) apply false
}
