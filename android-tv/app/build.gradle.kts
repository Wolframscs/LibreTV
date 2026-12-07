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
        versionCode = 1
        versionName = "1.0.0"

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
