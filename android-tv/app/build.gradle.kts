plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val defaultServerUrl: String = (project.findProperty("serverUrl") as String? ?: "http://192.168.1.5:8080").trim().ifEmpty { "http://192.168.1.5:8080" }
val escapedServerUrl: String = defaultServerUrl
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")

android {
    namespace = "com.libretv.tv"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.libretv.tv"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "2.0.0"

        ndk {
            // 覆盖 32 位 Android 9 投影仪（armeabi-v7a）与 64 位设备（arm64-v8a）
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }

        buildConfigField("String", "DEFAULT_SERVER_URL", "\"$escapedServerUrl\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 使用调试签名即可直接侧载安装到投影仪/电视，无需额外维护 keystore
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
    implementation("org.mozilla.geckoview:geckoview:130.0.20240829075237")
}
