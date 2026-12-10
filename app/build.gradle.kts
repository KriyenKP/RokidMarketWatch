import java.util.Properties

// Dev credentials (gitignored). Baked into DEBUG builds only, so the developer skips the QR login.
val exness = Properties().apply {
    rootProject.file("exness.local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun exnessProp(name: String) = "\"" + exness.getProperty(name, "").trim() + "\""

// Release signing (gitignored). Back up release.jks + keystore.properties: updates must be signed with the same key.
val signing = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.rokid.marketwatch"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.rokid.marketwatch"
        minSdk = 28
        targetSdk = 32
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        if (signing.getProperty("storeFile") != null) create("release") {
            storeFile = rootProject.file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    lint {
        // Sideloaded onto Rokid glasses (Android 12L), not published on Google Play.
        disable += "ExpiredTargetSdkVersion"
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        debug {
            buildConfigField("String", "DEV_API_KEY", exnessProp("EXNESS_API_KEY"))
            buildConfigField("String", "DEV_API_SECRET", exnessProp("EXNESS_API_SECRET"))
            buildConfigField("String", "DEV_ACCOUNT_ID", exnessProp("EXNESS_ACCOUNT_ID"))
            buildConfigField("String", "DEV_GATEWAY", exnessProp("EXNESS_GATEWAY_HOST"))
        }
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            buildConfigField("String", "DEV_API_KEY", "\"\"")
            buildConfigField("String", "DEV_API_SECRET", "\"\"")
            buildConfigField("String", "DEV_ACCOUNT_ID", "\"\"")
            buildConfigField("String", "DEV_GATEWAY", "\"\"")
            isMinifyEnabled = false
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
    // QR decoding for the camera login (same library and version as the Rokid Zapper app).
    implementation("com.google.zxing:core:3.5.3")
}
