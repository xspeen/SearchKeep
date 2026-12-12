import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.searchkeep.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.searchkeep.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 3
        versionName = "1.1.1"
    }

    // Release signing: uses the committed keystore (see keystore/README note in root README).
    // If the keystore is absent (e.g. a fork), release builds fall back to unsigned.
    val releaseSigner = signingConfigs.create("release") {
        val propsFile = rootProject.file("keystore.properties")
        val ksFile = rootProject.file("keystore/searchkeep.jks")
        if (propsFile.exists() && ksFile.exists()) {
            val props = Properties().apply { propsFile.inputStream().use { load(it) } }
            storeFile = ksFile
            storePassword = props.getProperty("storePassword")
            keyAlias = props.getProperty("keyAlias")
            keyPassword = props.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (releaseSigner.storeFile != null) releaseSigner else null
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
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.webkit:webkit:1.8.0")
}
