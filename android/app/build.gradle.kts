import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.compose")
    id("io.github.takahirom.roborazzi") version "1.81.0" // screenshots of the screens, rendered on the JVM
}

android {
    namespace = "dev.a3ro.qenlomemory"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.a3ro.qenlomemory"
        minSdk = 26 // Android 8: variable fonts, isShowingHintText, java.time
        targetSdk = 36
        val release = "0.6.0"
        val (major, minor, patch) = release.split(".").map { it.toInt() }
        require(major in 0..2099 && minor in 0..999 && patch in 0..999)
        versionCode = major * 1_000_000 + minor * 1000 + patch
        versionName = release
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // phones (arm64) and the emulator (x86_64); onnxruntime ships a native library per ABI
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    androidResources { noCompress += "onnx" }
    testOptions { unitTests { isIncludeAndroidResources = true } }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// the model is built by scripts/prepare_model.py, not committed (34 MB). Fail early with the fix if it's missing.
val modelDir = file("src/main/assets/model")
tasks.named("preBuild") {
    doFirst {
        check(file("$modelDir/model.onnx").exists()) {
            "app/src/main/assets/model/model.onnx is missing. Run: python scripts/prepare_model.py (see android/README.md)"
        }
    }
}

dependencies {
    implementation(project(":engine"))
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    val compose = platform("androidx.compose:compose-bom:2025.06.01")
    implementation(compose)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    androidTestImplementation(compose)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.5.2")

    testImplementation(compose)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.81.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.81.0")
}
