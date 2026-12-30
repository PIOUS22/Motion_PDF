plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// GitHub Actions sets these. The run number grows on every release, so Android accepts it as an update.
val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
val repo = System.getenv("GITHUB_REPOSITORY") ?: ""
val keystore: String? = System.getenv("KEYSTORE_FILE")

android {
    namespace = "com.piash.motionpdf"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.piash.motionpdf" // never change this, or updates stop installing
        minSdk = 26
        targetSdk = 35
        // phones are ARM; leaving out the others keeps the APK small
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
        versionCode = build
        versionName = "1.0.$build"
        buildConfigField("String", "GITHUB_REPO", "\"$repo\"")
        // empty values build the app without accounts
        buildConfigField("String", "SUPABASE_URL", "\"${System.getenv("SUPABASE_URL")?.trim() ?: ""}\"")
        buildConfigField("String", "SUPABASE_KEY", "\"${System.getenv("SUPABASE_ANON_KEY")?.trim() ?: ""}\"")
    }
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = "motionpdf"
            keyPassword = System.getenv("KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi"
        )
    }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") // text search, highlight text, contents
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0") // scan paper
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0") // OCR, English and Bangla
}
