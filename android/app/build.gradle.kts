plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.tandembuds.app"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.tandembuds.app"
        // The app needs Android 17 to do anything useful (see PodService). It targets 36 because apps targeting 37
        // may not change the volume from a service that Bluetooth started, which "Lower music when I talk" relies on.
        minSdk = 36
        targetSdk = 36
        versionCode = 3
        versionName = "1.2"
    }
    buildTypes {
        release {
            // Signed with this PC's debug key: fine for your own phone, not for a store.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; aidl = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.08.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.0")
    // Some Android 17 builds reject the official API for the AirPods channel, so the app needs the older hidden one.
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.2")
    // Runs MicHelper with debug (ADB) rights, for the HD microphone.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
}
