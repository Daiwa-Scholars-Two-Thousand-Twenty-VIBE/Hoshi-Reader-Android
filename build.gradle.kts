// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.ksp) apply false
    // Shiori: Baseline Profile generation (app/shiori.gradle, baselineprofile/).
    id("androidx.baselineprofile") version "1.5.0" apply false
}
