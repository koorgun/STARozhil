plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "ru.koorgun.weatherrun"
    compileSdk = 36
    defaultConfig {
        applicationId = "ru.koorgun.weatherrun"
        minSdk = 26
        targetSdk = 36
        versionCode = 12
        versionName = "1.2"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    signingConfigs {
        create("release") {
            storeFile = file(System.getenv("ANDROID_KEYSTORE_FILE") ?: "missing-release-key.p12")
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD") ?: ""
            keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "starozhil"
            keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: storePassword
        }
    }
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
        }
    }
}
dependencies {
    implementation("us.dustinj.timezonemap:timezonemap:4.5") {
        exclude(group = "com.github.luben", module = "zstd-jni")
    }
    implementation("com.github.luben:zstd-jni:1.4.9-5@aar")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
