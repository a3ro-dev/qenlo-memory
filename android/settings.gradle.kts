// The phone app (:app) needs the Android SDK; the memory engine (:engine) is plain Kotlin and builds anywhere.
// So :app is only included where an SDK is present (ANDROID_HOME, or sdk.dir in local.properties), and
// `gradle :engine:test` works on any machine with a JDK.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    // the android plugin's version lives here and is only fetched when :app is included (see below)
    plugins {
        id("com.android.application") version "8.13.0"
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "qenlo-memory-android"
include(":engine")

val hasSdk = System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null ||
    file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") }
if (hasSdk) include(":app")
