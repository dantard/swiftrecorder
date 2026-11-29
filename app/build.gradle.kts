plugins {
    alias(libs.plugins.android.application)
}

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

    // Background transcription (WorkManager): on-device :whisper module, or Groq/OpenAI over OkHttp
    implementation(libs.androidx.work.runtime)
    implementation(libs.okhttp)
    implementation(project(":whisper"))

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}