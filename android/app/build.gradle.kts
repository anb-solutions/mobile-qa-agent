import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.anbsolutions.mobileqa"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.anbsolutions.mobileqa"
        // Android 11+: needed for accessibility screenshots and IME actions.
        minSdk = 30
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.0-poc"
    }

    signingConfigs {
        // A fixed debug key, committed on purpose, so each CI build installs over the previous one.
        // It is for this proof of concept only and must never sign a release.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += "META-INF/*.kotlin_module"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("com.anbsolutions.mobileqa:core:0.1.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
