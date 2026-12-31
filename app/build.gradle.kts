import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    kotlin("plugin.serialization") version "2.0.21"
}

// ===== 版本号自动递增 =====
// 每次执行 Gradle 配置（任何一次编译/改动）都会从 version.properties 读出并 +1 写回，
// 同时把新版本号注入 BuildConfig.VERSION_TAG，顶栏自动显示，无需手工改任何文件。
val versionFile = file("version.properties")
val versionProps = Properties()
if (versionFile.exists()) versionFile.inputStream().use { versionProps.load(it) }
val autoVersionCode = (versionProps.getProperty("versionCode")?.toIntOrNull() ?: 20004) + 1
versionProps.setProperty("versionCode", autoVersionCode.toString())
versionFile.outputStream().use { versionProps.store(it, "auto bumped on each build") }
val autoVersionName = "2.0.${autoVersionCode - 20000}"
println("[auto-version] => code=$autoVersionCode name=$autoVersionName")

android {
    namespace = "com.xiaozhi.ai"
    compileSdk = 35
    buildToolsVersion = "34.0.0"
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.xiaozhi.ai"
        minSdk = 29
        targetSdk = 35
        versionCode = autoVersionCode
        versionName = autoVersionName
        buildConfigField("String", "VERSION_TAG", "\"v${autoVersionCode}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        
        // 配置NDK
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
        
        // 配置CMake
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    // 配置外部native构建
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // 固定签名密钥，保证每次重新编译都能覆盖安装
    signingConfigs {
        create("persistent") {
            storeFile = file("../debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("persistent")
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
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
        prefab = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.opus.v131)

    // WebSocket
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    
    // JSON处理
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    
    // 协程
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    
    // ViewModel
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")
    
    // 权限处理
    implementation("com.google.accompanist:accompanist-permissions:0.32.0")
    
    // 音频处理和Opus编解码
    implementation("com.github.paramsen:noise:2.0.0")
    
    // 导航
    implementation("androidx.navigation:navigation-compose:2.7.6")
    
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}