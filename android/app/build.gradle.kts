import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.dsh.remote"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.dsh.remote"
        minSdk = 26
        targetSdk = 36
        versionCode = 10002
        versionName = "1.0.2"
    }

    // Release signing:
    // 1) CI/local env DSH_RELEASE_KEYSTORE + passwords/alias override everything.
    // 2) Otherwise the bundled dsh-remote.jks keeps every release build signed with the same
    //    key, so updating the APK preserves app data (SharedPreferences / cached images).
    // 3) Only when the bundled keystore is missing the debug key is used as a last resort.
    val releaseKeystore = System.getenv("DSH_RELEASE_KEYSTORE")
    val bundledKeystore = rootProject.file("dsh-remote.jks")
    val useBundledKeystore = releaseKeystore.isNullOrBlank() && bundledKeystore.exists()
    signingConfigs {
        if (!releaseKeystore.isNullOrBlank()) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("DSH_RELEASE_STORE_PASSWORD")
                keyAlias = System.getenv("DSH_RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("DSH_RELEASE_KEY_PASSWORD")
            }
        }
        if (useBundledKeystore) {
            create("bundled") {
                storeFile = bundledKeystore
                storePassword = "dshremote"
                keyAlias = "dshremote"
                keyPassword = "dshremote"
            }
        }
    }

    buildTypes {
        debug {
            // 本地 debug 构建也用同一把 bundled key，这样 debug 与 release 包可以互相覆盖安装、保留设置。
            if (useBundledKeystore) signingConfig = signingConfigs.getByName("bundled")
        }
        release {
            signingConfig = when {
                !releaseKeystore.isNullOrBlank() -> signingConfigs.getByName("release")
                useBundledKeystore -> signingConfigs.getByName("bundled")
                else -> signingConfigs.getByName("debug")
            }
            // Release 开启 R8 压缩/混淆 + 资源压缩（debug 保持不压缩，方便调试）。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")

    implementation(platform("androidx.compose:compose-bom:2026.02.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // 二维码扫描（CaptureActivity + zxing core），用于连接页/设置页扫码。
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    // zstd 解压/压缩：解析并增量续写 DSH 原始会话文件 session.v4.jsonl.zstd。
    implementation("com.github.luben:zstd-jni:1.5.7-4@aar")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
