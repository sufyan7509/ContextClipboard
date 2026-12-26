plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// GitHub passes -PversionCode=<run number>, so every build is newer than the last one
val vCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1

// Version names: 12, 12.1 ... 12.10, then 12.0.1 ... 12.0.10, then 12.0.0.1 ...
// Build number 12 was version "12". Every build after it counts up by one.
val baseBuild = 12
fun versionNameFor(code: Int): String {
    val n = code - baseBuild
    if (n <= 0) return "$baseBuild"
    val level = (n - 1) / 10
    val step = (n - 1) % 10 + 1
    return "$baseBuild." + "0.".repeat(level) + "$step"
}

android {
    namespace = "com.contextclipboard"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.contextclipboard"
        minSdk = 24
        targetSdk = 34
        versionCode = vCode
        versionName = versionNameFor(vCode)
    }
    // Same key every build, so new APKs install as an UPDATE over the old app
    signingConfigs {
        create("main") {
            storeFile = file("../release.keystore")
            storePassword = "contextclip"
            keyAlias = "contextclip"
            keyPassword = "contextclip"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("main")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
