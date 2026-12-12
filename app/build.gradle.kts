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
        versionCode = 25
        versionName = "4.4"
        // Offline subtitles: whisper.cpp is built for 64-bit ARM phones only
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_static"); cppFlags += "-O3" } }
    }
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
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
    }
}

ksp { arg("room.generateKotlin", "true") }

tasks.withType<Test> {
    // Pass -Dlive=true to Gradle to run the network tests against real feeds.
    systemProperty("live", System.getProperty("live") ?: "false")
    systemProperty("url", System.getProperty("url") ?: "")
    systemProperty("details", System.getProperty("details") ?: "")
    systemProperty("capture", System.getProperty("capture") ?: "false")
    systemProperty("roborazzi.test.record", "true")
    systemProperty("screenshotDir", rootProject.file("app/screenshots").absolutePath)
    systemProperty("store", System.getProperty("store") ?: "")
    systemProperty("index", System.getProperty("index") ?: "")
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
    implementation(libs.jsoup)
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.media3.okhttp)
    implementation(libs.datastore.preferences)
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation("androidx.work:work-testing:2.9.1")
    // Screenshot tests (Robolectric native graphics + Roborazzi), written to app/screenshots
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.33.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.33.0")
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
