plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "io.github.tvhtv"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "io.github.tvhtv"
        minSdk = 26
        targetSdk = 36
        // CI passes -PversionCode / -PversionName (from the release tag); local builds use these.
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 5
        versionName = (project.findProperty("versionName") as String?) ?: "0.3.2"
    }

    // Updates must be signed with the same key as the installed app. The key is NOT in the
    // repo: locally it's keystore/live-tv.keystore; in CI it's restored from a GitHub secret.
    // Keep a backup — without it, installed copies can't be updated.
    val releaseKeystore = rootProject.file(System.getenv("LIVE_TV_KEYSTORE") ?: "keystore/live-tv.keystore")
    signingConfigs {
        create("liveTv") {
            storeFile = releaseKeystore
            storePassword = System.getenv("LIVE_TV_KEYSTORE_PASSWORD") ?: "android"
            keyAlias = System.getenv("LIVE_TV_KEY_ALIAS") ?: "androiddebugkey"
            keyPassword = System.getenv("LIVE_TV_KEY_PASSWORD") ?: "android"
        }
    }

    buildTypes {
        release {
            // R8 makes a big difference to Compose UI speed on TV hardware.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Personal sideload build: sign release with the debug key.
            // Without the key (e.g. a fresh clone) release builds fall back to the debug key.
            signingConfig = if (releaseKeystore.exists()) signingConfigs.getByName("liveTv") else signingConfigs.getByName("debug")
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
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3") // text fields on the setup screen
    implementation("androidx.tv:tv-material:1.1.0")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.tvprovider:tvprovider:1.1.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")

    // Pinned to 1.9.x to match the FFmpeg audio decoder below (built by Jellyfin against Media3 1.9).
    val media3 = "1.9.4"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // Software decoding for audio the TV hardware can't handle, e.g. MP2 on UK SD channels.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1")

    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("io.github.rburgst:okhttp-digest:3.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
}
