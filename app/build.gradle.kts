plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// CI run number becomes the version, so each new APK installs over the previous one.
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
// Where the in-app updater looks for new releases ("owner/repo").
val githubRepo = System.getenv("GITHUB_REPOSITORY") ?: "hoaibao2507/vintage-cam"

android {
    namespace = "com.vintagecam.app"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.vintagecam.app"
        minSdk = 29
        targetSdk = 35
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
    }

    signingConfigs {
        create("release") {
            val privateStore = System.getenv("SIGNING_STORE_FILE")
            if (privateStore != null) {
                // Private key supplied by CI secrets.
                storeFile = file(privateStore)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            } else {
                // Public "dev" key committed to the repo: fine for sideloading on your own
                // phone, and keeps every build installable over the previous one.
                // Do NOT use it for a Play Store release.
                storeFile = rootProject.file("keystore/vintagecam-dev.jks")
                storePassword = "vintagecam"
                keyAlias = "vintagecam"
                keyPassword = "vintagecam"
            }
        }
    }

    buildTypes {
        release {
            // ML Kit's segmentation runtime (libxeno_native.so) is ~16-22 MB per CPU architecture.
            // Every phone this app targets (Android 10+) is arm64, so ship only that one: the APK
            // is ~25 MB instead of ~78 MB. Debug keeps all ABIs so it still installs on emulators.
            ndk { abiFilters += "arm64-v8a" }
            // R8 makes Compose noticeably faster in release builds and strips unused icons.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // Keep ML Kit TFLite & MediaPipe graph uncompressed so AssetManager.openFd succeeds in release APKs.
        noCompress += listOf("tflite", "binarypb")
    }
}

dependencies {
    implementation(project(":filter"))

    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.extensions)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.exifinterface)
    implementation(libs.mlkit.segmentation.selfie)
    implementation(libs.litert)
    implementation(libs.litert.gpu)

    testImplementation(libs.junit)
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
