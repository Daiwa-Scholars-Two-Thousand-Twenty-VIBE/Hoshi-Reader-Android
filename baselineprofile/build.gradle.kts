// Shiori-only module: generates the app's Baseline Profile (startup and first-use speed) on an
// emulator. Included by one line in settings.gradle.kts; see docs/SHIORI_FORK_SEAMS.md.
//
//   ./gradlew :app:generateBaselineProfile -PreleaseAbi=x86_64     # with an emulator running
//
// The result lands in app/src/release/generated/baselineProfiles/ and is committed.
plugins {
    id("com.android.test")
    id("androidx.baselineprofile")
}

android {
    namespace = "moe.antimony.hoshi.shiori.baselineprofile"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 28
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    targetProjectPath = ":app"
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

baselineProfile {
    // Use the emulator or device that is already running (CI and the Legion both have one).
    useConnectedDevices = true
}

dependencies {
    implementation("androidx.test.ext:junit:1.3.0")
    implementation("androidx.test.uiautomator:uiautomator:2.3.0")
    implementation("androidx.benchmark:benchmark-macro-junit4:1.5.0")
}
