plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.nanji.comfyworkbench"
    compileSdk = 36

    val ciKeystorePath = System.getenv("COMFYWORKBENCH_KEYSTORE_PATH").orEmpty()
    // CI 构建阶段只产出未签名 APK，由隔离的签名 job 用 apksigner 签名，仓库构建代码接触不到 keystore。
    val unsignedRelease = System.getenv("COMFYWORKBENCH_UNSIGNED") == "1"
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
        versionCode = 119
        versionName = "1.1.13"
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
            signingConfig = when {
                unsignedRelease -> null
                ciKeystorePath.isNotBlank() -> signingConfigs.getByName("release")
                else -> signingConfigs.getByName("debug")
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
    // 必须 enforcedPlatform：Kyant Backdrop 的模块元数据声明了 Compose 1.9.4，
    // 普通 platform 会被它把 Compose 抬到 1.9.4（连带 lifecycle 2.9.4），而 AGP 8.7.3
    // 自带 lint 的 Kotlin analysis API 读不了 1.9.4 lint 检查器，:app:lintDebug 会
    // 直接 IncompatibleClassChangeError 崩溃；钉死 BOM 版本保证编译/运行/lint 一致。
    val composeBom = enforcedPlatform("androidx.compose:compose-bom:2025.06.00")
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
    // 液态玻璃：Kyant Backdrop（vibrancy + blur + lens 的 AGSL/RuntimeShader 效果链）
    // 与参考项目 LootArchive 使用同一版本；具体材质在 ui/WbLiquidGlass.kt 接入。
    implementation("io.github.kyant0:backdrop:1.0.0")
    implementation("io.github.kyant0:capsule:2.1.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
