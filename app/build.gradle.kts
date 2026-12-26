plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// GitHub passes -PversionCode=<run number>, so every build is newer than the last one
val vCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "com.contextclipboard"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.contextclipboard"
        minSdk = 24
        targetSdk = 34
        versionCode = vCode
        versionName = "1.$vCode"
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
