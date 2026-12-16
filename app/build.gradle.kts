plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.day.auraglass"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.day.auraglass"
        minSdk = 33          // AGSL RuntimeShader needs Android 13
        targetSdk = 35
        versionCode = 80
        versionName = "5.1.7"
    }

    // The key every published Pulse APK is signed with (CI fetches it), so builds install as updates.
    val pulseKey = file(System.getProperty("user.home") + "/.android/pulse.keystore")
    signingConfigs {
        create("pulse") {
            storeFile = pulseKey
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (pulseKey.exists()) signingConfigs.getByName("pulse") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

// No libraries: Pulse uses only the Android framework and the Kotlin standard library.
