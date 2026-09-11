plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.droiddesk.android"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.droiddesk.android"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }
    signingConfigs {
        create("release") {
            storeFile = file("../../droiddesk-release.jks")
            storePassword = "CHANGE_ME_STORE_PASSWORD"
            keyAlias = "CHANGE_ME_KEY_ALIAS"
            keyPassword = "CHANGE_ME_KEY_PASSWORD"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("org.java-websocket:Java-WebSocket:1.5.4")
}
