plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)   // Compose compiler plugin (Kotlin 2.x); AGP 9 provides built-in Kotlin
    alias(libs.plugins.ksp)              // for Room
}

android {
    namespace = "com.fahad.offlineagent"
    //compileSdk = 37

    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.fahad.offlineagent"
        minSdk = 26   // LiteRT-LM AAR minSdk is 24; 26 chosen for per-app storage behavior
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // AGP 9 built-in Kotlin support follows the Java target above.
    // Don't compress the model if you ever bundle it as an asset
    androidResources { noCompress += listOf("litertlm", "gguf") }
}

dependencies {
    // On-device LLM (LiteRT-LM), pinned for reproducible builds.
    implementation(libs.litertlm.android)
    // On-device GGUF inference (llama.cpp JNI, prebuilt AAR, no NDK required).
    implementation(libs.llamacpp.kotlin)

    // Compose
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)

    // Local storage
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.coroutines.android)
}
