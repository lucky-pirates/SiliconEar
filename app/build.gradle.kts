plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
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
        versionCode = 1
        versionName = "0.1.0"
        // TPU transcription (LiteRT NPU) is arm64 only.
        ndk { abiFilters.add("arm64-v8a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

    testImplementation("junit:junit:4.13.2")
    // org.json in unit tests on the PC (Android only has empty stubs in tests).
    testImplementation("org.json:json:20240303")
}
