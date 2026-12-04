plugins {
    alias(libs.plugins.android.application) apply false
    // Puts this Kotlin version on the classpath for AGP's built in Kotlin support
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
