plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The server address built into the app: SERVER_URL=https://... ./gradlew assembleRelease
val serverUrl: String = System.getenv("SERVER_URL") ?: "https://phoneagent-ruby.vercel.app"

android {
    namespace = "app.phoneagent"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.phoneagent"
        minSdk = 30
        targetSdk = 34
        versionCode = 17
        versionName = "0.10.1"
        resValue("string", "server_url", serverUrl)
    }

    signingConfigs {
        // The public copy has no release key: CI makes a throwaway test key (ci-test.jks) before building.
        create("release") {
            storeFile = file(System.getenv("PILOT_KEYSTORE") ?: "ci-test.jks")
            storePassword = System.getenv("PILOT_KEYSTORE_PASSWORD") ?: "android"
            keyAlias = System.getenv("PILOT_KEY_ALIAS") ?: "test"
            keyPassword = System.getenv("PILOT_KEYSTORE_PASSWORD") ?: "android"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
        // The emulator tests' build: the release build plus TestReceiver (src/ci), signed with the same key.
        create("ci") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
    lint { abortOnError = false; checkReleaseBuilds = false }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Accounts: Firebase Auth, and google sign-in through Android's Credential Manager.
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    testImplementation("junit:junit:4.13.2")
}
