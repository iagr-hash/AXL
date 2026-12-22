plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.nvidiachat"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.example.nvidiachat"
        minSdk = 24
        targetSdk = 35
        versionCode = 12
        versionName = "1.11"
    }

    signingConfigs {
        getByName("debug") {
            // Same debug key as the old CLI build, so this APK updates over it.
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Shared AXL SDK. Android has its own org.json, so leave the jar out.
    implementation(project(":sdk")) {
        exclude(group = "org.json", module = "json")
    }
}
