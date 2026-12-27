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
        versionCode = 2
        versionName = "0.2.0"
        ndk { abiFilters += "arm64-v8a" }   // aarch64 only; Bedrock/32-bit are out of scope
    }

    // Release builds are signed only in CI (scripts/release-key.sh puts the key at $REMC_KEYSTORE).
    val keystore = System.getenv("REMC_KEYSTORE")?.let(::file)
    if (keystore != null) signingConfigs.create("release") {
        storeFile = keystore; storePassword = "remc-release"; keyAlias = "remc"; keyPassword = "remc-release"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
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

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true   // Robolectric needs merged resources/assets (themes, web panel files)
        unitTests.all {
            it.maxHeapSize = "2g"
            it.environment("LC_ALL", "C.UTF-8")   // Android file names are UTF-8; a POSIX-locale JVM would turn 한글 into ??
            // -Premc.live=true runs the tests that call the real download APIs (network); -Premc.shots=<dir> saves screenshots
            it.systemProperty("remc.live", (project.findProperty("remc.live") ?: "false").toString())
            it.systemProperty("remc.shots", (project.findProperty("remc.shots") ?: "").toString())
            it.testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; showStandardStreams = false }
        }
    }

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
    testImplementation("org.robolectric:robolectric:4.18.1")   // host tests of the real Android code (lifecycle, web panel, screens)
}
