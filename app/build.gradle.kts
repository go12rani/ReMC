plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.remc.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.remc.app"
        minSdk = 29          // Android 10+ (the exec-from-app-data ban is the whole reason for the jniLibs trick)
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += "arm64-v8a" }   // aarch64 only; Bedrock/32-bit are out of scope
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    packaging {
        jniLibs {
            // Required: native libs must be physically extracted to nativeLibraryDir so we can exec them.
            useLegacyPackaging = true
            // Never strip/touch the bundled JRE (and its non-ELF "data" files disguised as .so).
            keepDebugSymbols += "**/*.so"
        }
    }

    testOptions { unitTests.isReturnDefaultValues = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // No runtime deps: native Views + a tiny built-in HTTP server for the LAN panel.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // real org.json for JVM unit tests (android.jar only has stubs)
}
