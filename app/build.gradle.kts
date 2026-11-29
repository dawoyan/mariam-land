plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.dawoyan.roomik"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.dawoyan.mariamland"
        minSdk = 26
        targetSdk = 35
        versionCode = 61
        versionName = "0.10.8"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // real phones only: keeps the AI engine for emulators out of the APK
        ndk { abiFilters += listOf("arm64-v8a") }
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
    // native libraries compressed in the APK: smaller to download, unpacked on install
    packaging { jniLibs { useLegacyPackaging = true } }
    buildFeatures {
        compose = true
    }

    // The APK is named after the app and its version, never app-debug.apk.
    applicationVariants.all {
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName = "mariam-land-$versionName.apk"
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation("com.google.mlkit:genai-prompt:1.0.0-beta4")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.google.mediapipe:tasks-genai:0.10.24")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.1")
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    androidTestImplementation("androidx.test:runner:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
