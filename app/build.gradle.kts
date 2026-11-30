plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.sneha.videotracker"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sneha.videotracker"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "3.2"
        // yt-dlp ships native Python/FFmpeg per ABI; phones only (keeps the APK about half the size)
        ndk { abiFilters += ((project.findProperty("abi") as String?)?.split(",") ?: listOf("arm64-v8a", "armeabi-v7a")) }  // -Pabi=arm64-v8a for a 64-bit-only APK
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // youtubedl-android runs its bundled binaries from the extracted native lib folder
        jniLibs.useLegacyPackaging = true
    }
}

ksp { arg("room.generateKotlin", "true") }

tasks.withType<Test> {
    // Pass -Dlive=true to Gradle to run the network tests against real feeds.
    systemProperty("live", System.getProperty("live") ?: "false")
    systemProperty("url", System.getProperty("url") ?: "")
    systemProperty("details", System.getProperty("details") ?: "")
    systemProperty("capture", System.getProperty("capture") ?: "false")
    systemProperty("store", System.getProperty("store") ?: "")
    systemProperty("index", System.getProperty("index") ?: "")
    systemProperty("ytdlpDir", System.getProperty("ytdlpDir") ?: "")
    systemProperty("pluginsDir", rootProject.file("plugins").absolutePath)
    systemProperty("goldenDir", rootProject.file("app/src/test/resources/golden").absolutePath)
    testLogging { events("passed", "skipped", "failed"); showStandardStreams = true }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.okhttp)
    implementation(libs.okhttp.doh)
    implementation(libs.youtubedl.library)
    implementation(libs.youtubedl.ffmpeg)
    implementation(libs.jsoup)
    implementation(libs.coil.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.ui)
    implementation(libs.media3.okhttp)
    implementation(libs.datastore.preferences)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
