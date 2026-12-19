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
        versionCode = 4
        versionName = "2.1.0"

        ndk {
            // 仅保留 32 位 ARM（armeabi-v7a），适配 Android 9 投影仪并大幅减小 APK 体积
            abiFilters += listOf("armeabi-v7a")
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
