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
        versionCode = 2
        versionName = "1.0.1"
    }

    // Release signing is supplied by CI (or a local keystore) through environment variables:
    // DSH_RELEASE_KEYSTORE, DSH_RELEASE_STORE_PASSWORD, DSH_RELEASE_KEY_ALIAS, DSH_RELEASE_KEY_PASSWORD.
    val releaseKeystore = System.getenv("DSH_RELEASE_KEYSTORE")
    signingConfigs {
        if (!releaseKeystore.isNullOrBlank()) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("DSH_RELEASE_STORE_PASSWORD")
                keyAlias = System.getenv("DSH_RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("DSH_RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // CI without a release keystore still has to produce an installable APK:
            // fall back to the debug key (plain sideload build, never for the Play Store).
            signingConfig = if (releaseKeystore != null && releaseKeystore.isNotBlank()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = false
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

    debugImplementation("androidx.compose.ui:ui-tooling")
}