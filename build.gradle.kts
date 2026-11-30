plugins {
    id("com.android.application") version "9.5.0" apply false
    // AGP 9 compiles Kotlin by itself (built-in Kotlin), so the kotlin-android plugin is gone.
    // The Compose compiler plugin still comes from the Kotlin version below.
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20" apply false
}
