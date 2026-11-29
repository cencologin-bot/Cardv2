plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.carddetector"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.carddetector"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "0.5.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // Los dispositivos x86 de 32 bits ya no existen en la práctica; ahorra ~25 % del APK.
            excludes += setOf("lib/x86/**")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.opencv:opencv:4.14.0")

    testImplementation("junit:junit:4.13.2")
}
