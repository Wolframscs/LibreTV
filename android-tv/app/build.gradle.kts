plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val defaultServerUrl: String = (project.findProperty("serverUrl") as String? ?: "http://192.168.1.5:8080")
    .trim()
    .ifEmpty { "http://192.168.1.5:8080" }
val escapedServerUrl: String = defaultServerUrl
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")

android {
    namespace = "com.libretv.tv"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.libretv.tv"
        minSdk = 21
        targetSdk = 33
        versionCode = 14
        versionName = "3.3.0"

        buildConfigField("String", "DEFAULT_SERVER_URL", "\"$escapedServerUrl\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        getByName("debug") {
            // 同时开启 V1 + V2 签名，兼容老版本安卓电视自带安装器
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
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
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // 原生硬解 HLS 视频播放器（Media3 / ExoPlayer）
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")

    // 轻量图片加载与磁盘缓存（仅占少量 cacheDir 空间，支持一键清理）
    implementation("io.coil-kt:coil:2.6.0")
}
