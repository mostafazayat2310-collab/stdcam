plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val withRnnoise = (project.findProperty("withRnnoise") as String?) == "true"

android {
    namespace = "com.studiocam"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.studiocam"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so the APK installs directly.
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
    if (withRnnoise) {
        defaultConfig {
            ndk { abiFilters.add("arm64-v8a") }
        }
        externalNativeBuild {
            cmake { path = file("src/main/cpp/CMakeLists.txt") }
        }
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
