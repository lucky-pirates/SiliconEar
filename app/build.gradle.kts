plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.siliconear"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.luckypirates.siliconear"
        // Zvuk od volajúcej appky rúrou (RecognizerIntent.EXTRA_AUDIO_SOURCE) je od Androidu 13;
        // NPU runtime Google Tensor potrebuje aspoň 31. Pixel 10 má Android 16+.
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // Prepis na TPU (LiteRT NPU) je len pre arm64.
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

    // Knižnice NPU runtime (Google Tensor) sa rozbalia na disk, dispatch knižnica sa načítava podľa cesty.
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
    // Verzia musí sedieť s kompilátorom modelov (ai-edge-litert 2.3.0), pozri Hermesoid tools/canary-tpu.
    implementation("com.google.ai.edge.litert:litert:2.3.0")
    implementation("com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.3.0")

    testImplementation("junit:junit:4.13.2")
    // org.json v unit testoch na PC (Android ho v testoch nemá, len prázdne stuby).
    testImplementation("org.json:json:20240303")
}
