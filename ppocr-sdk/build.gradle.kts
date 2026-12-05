// Vendored from PaddlePaddle/PaddleOCR (deploy/ppocr-android/ppocr-sdk),
// commit 5cf9233 (main, 2026-12-05), Apache-2.0. Copied unchanged except
// this build file, which is adapted to this project's toolchain:
// AGP 8.5.2 + Kotlin 1.9.24 (upstream uses AGP 8.7.3 + Kotlin 2.1.0 and a
// version catalog, which this project does not have). The SDK sources
// themselves use no Kotlin 2.x-only syntax and no API 26+ calls, so they
// compile under Kotlin 1.9.24. minSdk stays 24 (ONNX Runtime's own AAR
// declares minSdk 24; OpenCV declares 21) — see the app's report.
//
// Models are NOT downloaded: PP-OCRv6_tiny det/rec ONNX models are bundled
// in src/main/assets/models/ (det ~1.7MB, rec ~4.3MB, config ~55KB).
// To use the more accurate PP-OCRv6_small models instead, replace those
// three files with the small ones from HuggingFace
// (PaddlePaddle/PP-OCRv6_small_det_onnx + PP-OCRv6_small_rec_onnx) —
// no code change needed.

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.paddle.ocr"
    compileSdk = 34

    defaultConfig {
        minSdk = 24
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            consumerProguardFiles("proguard-rules.pro")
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
    // ONNX Runtime Android 1.21.1 (upstream version) — the inference engine.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.21.1")
    // OpenCV Android 4.5.3 (upstream version) — the SDK uses Mat/Imgproc
    // for detection preprocessing, text-line cropping and DB post-processing.
    implementation("com.quickbirdstudios:opencv:4.5.3")
    // Coroutines 1.8.1 (upstream uses 1.9.0, which needs Kotlin 2.x;
    // the SDK only uses withContext/Dispatchers, both in 1.8.1).
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.core:core-ktx:1.13.1")
}
