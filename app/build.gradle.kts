import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing key: keystore.properties in the project root (never committed), with
// storeFile, storePassword, keyAlias and keyPassword. Without it the release build is unsigned.
val signing = rootProject.file("keystore.properties").takeIf { it.isFile }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

android {
    namespace = "app.siliconear"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.luckypirates.siliconear"
        // Audio from the calling app through a pipe (RecognizerIntent.EXTRA_AUDIO_SOURCE) needs Android 13;
        // the Google Tensor NPU runtime needs at least 31. Pixel 10 ships with Android 16+.
        minSdk = 34
        targetSdk = 36
        versionCode = 14
        versionName = "0.2.12"
        // TPU transcription (LiteRT NPU) is arm64 only.
        ndk { abiFilters.add("arm64-v8a") }
    }

    signingConfigs {
        if (signing != null) create("release") {
            storeFile = rootProject.file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        // The debug build installs next to the release build (a different signature can't update it).
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            if (signing != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The NPU runtime libraries (Google Tensor) are extracted to disk; the dispatch library is loaded by path.
    packaging { jniLibs { useLegacyPackaging = true } }

    buildFeatures {
        compose = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    // The version must match the model compiler (ai-edge-litert 2.3.0).
    implementation("com.google.ai.edge.litert:litert:2.3.0")
    implementation("com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.3.0")
}

// LiteRT pulls in Play for On-device AI (model delivery as Google Play asset packs) and with it Google Play
// services. SiliconEar downloads its models itself, so it is left out: no Play services in the APK or manifest.
configurations.configureEach {
    exclude(group = "com.google.android.play", module = "ai-delivery")
}

dependencies {

    testImplementation("junit:junit:4.13.2")
    // org.json in unit tests on the PC (Android only has empty stubs in tests).
    testImplementation("org.json:json:20240303")
}
