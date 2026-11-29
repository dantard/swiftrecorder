import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Transcription settings live in local.properties (never committed):
//   TRANSCRIPTION_API_KEY=gsk_...
//   TRANSCRIPTION_BASE_URL=https://api.groq.com/openai/v1   (optional)
//   TRANSCRIPTION_MODEL=whisper-large-v3                     (optional; -turbo is cheaper but worse at language detection)
//   SUMMARY_MODEL=openai/gpt-oss-20b                         (optional; chat model for titles/summaries)
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun localProp(name: String, default: String) = localProps.getProperty(name, default)

android {
    namespace = "ws.pomelo.swiftrecorder"
    compileSdk = 37

    defaultConfig {
        applicationId = "ws.pomelo.swiftrecorder"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "TRANSCRIPTION_API_KEY", "\"${localProp("TRANSCRIPTION_API_KEY", "")}\"")
        buildConfigField("String", "TRANSCRIPTION_BASE_URL", "\"${localProp("TRANSCRIPTION_BASE_URL", "https://api.groq.com/openai/v1")}\"")
        buildConfigField("String", "SUMMARY_MODEL", "\"${localProp("SUMMARY_MODEL", "openai/gpt-oss-20b")}\"")
        buildConfigField("String", "TRANSCRIPTION_MODEL", "\"${localProp("TRANSCRIPTION_MODEL", "whisper-large-v3")}\"")
    }

    buildFeatures {
        buildConfig = true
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
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    
    // Transcription
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime)
    implementation(project(":whisper"))

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}