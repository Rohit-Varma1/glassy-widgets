plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.rohitvarma.glassywidgets"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.rohitvarma.glassywidgets"
        // Widget collections without a RemoteViewsService and tinted widget views need Android 12.
        minSdk = 31
        targetSdk = 37
        versionCode = 9
        versionName = "0.1.8-dev"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // CI restores the shared development key and points here, so its APKs update the installed
    // app; local builds keep using ~/.android/debug.keystore.
    signingConfigs {
        getByName("debug") {
            System.getenv("ANDROID_DEBUG_KEYSTORE_PATH")?.let {
                storeFile = file(it)
            }
        }
    }

    buildTypes {
        // The published build keeps the "debug" name, signing key and APK path but is not
        // debuggable, so Android compiles it fully instead of keeping it JIT-only for a debugger
        // (Rohit's rule, 2026-12-03: release builds on his devices, compiled). For a debugger or
        // `run-as`, build with -Pdebuggable on an emulator.
        getByName("debug") {
            isDebuggable = providers.gradleProperty("debuggable").isPresent
        }
    }
    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.work:work-runtime-ktx:2.11.2")
    // Google's authorization client, for the Google Tasks permission.
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
