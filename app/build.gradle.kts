plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pdfcustomizer.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.pdfcustomizer.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 4
        versionName = "2.0.1"
        ndk {
            // Most phones are arm64; keep armv7 for older phones.
            // Dropping x86/x86_64 halves the native-library size.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // Tesseract OCR (tess-two 9.1.0, Tesseract 4.1). Trained data for
    // ben+eng+urd+ara is bundled in app/src/main/assets/tessdata/.
    implementation("com.rmtheis:tess-two:9.1.0")
    // PaddleOCR on-device engine (vendored ppocr-sdk module, ONNX Runtime
    // + OpenCV). See PaddleOcr.kt / OcrSettings.kt. Models are bundled in
    // the module's assets (PP-OCRv6_tiny, ~6MB total).
    implementation(project(":ppocr-sdk"))
    // Encrypted local storage for the user's own AI API key.
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
}
