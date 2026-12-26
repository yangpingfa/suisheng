plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ypingfa.voiceagent"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ypingfa.voiceagent"
        minSdk = 29
        targetSdk = 34
        versionCode = 32
        versionName = "2.12"
        ndk {
            // P40 是 arm64；只打 arm64-v8a 的 so，减小 APK
            abiFilters.clear()
            abiFilters.add("arm64-v8a")
        }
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

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // 本地离线语音识别（sherpa-onnx + SenseVoice）
    implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v1.13.5")
}
