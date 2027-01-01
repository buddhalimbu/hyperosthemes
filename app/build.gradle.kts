plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.limbu.nexaos"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.limbu.nexaos"
        minSdk = 28
        targetSdk = 34
        versionCode = 1
        versionName = "1.0-beta1"
    }

    // A fixed key lets updates install over each other. It is private, so it is not in this repository.
    if (file("nexaos-test.keystore").exists()) signingConfigs.getByName("debug") {
        storeFile = file("nexaos-test.keystore")
        storePassword = System.getenv("NEXA_KEY") ?: ""
        keyAlias = "nexaos"
        keyPassword = System.getenv("NEXA_KEY") ?: ""
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += listOf("webp", "ttf") }
}

dependencies {
    implementation(project(":island"))
    implementation("androidx.annotation:annotation:1.8.2")
}
