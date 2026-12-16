plugins {
    id("com.android.application")
}

android {
    namespace = "com.newgen.launcher"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.newgen.launcher"
        minSdk = 26
        targetSdk = 34
        versionCode = 10
        versionName = "1.6.3"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Releases are debug-signed (see README), so assembleRelease gives an installable APK.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.coil-kt:coil:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
