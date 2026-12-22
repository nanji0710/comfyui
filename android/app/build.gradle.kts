plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.nanji.comfyworkbench"
    compileSdk = 36

    val ciKeystorePath = System.getenv("COMFYWORKBENCH_KEYSTORE_PATH").orEmpty()
    signingConfigs {
        if (ciKeystorePath.isNotBlank()) {
            create("release") {
                storeFile = file(ciKeystorePath)
                storePassword = System.getenv("COMFYWORKBENCH_KEYSTORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("COMFYWORKBENCH_KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("COMFYWORKBENCH_KEY_PASSWORD") ?: "android"
            }
        }
    }

    defaultConfig {
        applicationId = "com.nanji.comfyworkbench"
        minSdk = 31
        targetSdk = 36
        versionCode = 112
        versionName = "1.1.6"
    }

    buildTypes {
        debug {
            // Debug 保持不混淆，方便崩溃堆栈定位（CrashLog 里贴出来的行号才有意义）
            isMinifyEnabled = false
            isShrinkResources = false
        }
        release {
            // 本地默认使用本机 debug 证书签名 release（覆盖安装旧版本不丢数据）；
            // CI 通过 COMFYWORKBENCH_KEYSTORE_PATH 注入同一把签名 keystore。
            signingConfig = if (ciKeystorePath.isNotBlank()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // 注：原先的 io.github.kyant0:backdrop/capsule 已移除 —— 它的 drawBackdrop 在本机
    // （Android 14 + Adreno 750）采样正常但 blur/vibrancy/lens/highlight 全部静默失效，
    // 玻璃改用「graphicsLayer 截层 + 系统 RenderEffect 模糊 + 渐变材质」（见 ui/LiquidGlass.kt）。
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
