import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Fixed signing key (v1.8+): all versions share one keystore so updates
// install over the old version instead of forcing an uninstall. The
// keystore lives in the project (signing/release.keystore) and its
// passwords only in signing/signing.properties — never in chat or docs.
//
// The keystore is NOT published: `signing/` is git-ignored. When it is
// absent (e.g. someone building from the open-source checkout), debug
// builds fall back to the default debug key and release builds are left
// unsigned, so the project still compiles without any private key.
val signingProps = Properties().apply {
    val f = rootProject.file("signing/signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasFixedKey = signingProps.getProperty("storePassword") != null
    && signingProps.getProperty("keyPassword") != null
    && rootProject.file(
        signingProps.getProperty("storeFile", "signing/release.keystore")
    ).exists()

android {
    namespace = "com.forum.randomalarm"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.forum.randomalarm"
        minSdk = 26
        targetSdk = 35
        versionCode = 15
        versionName = "2.4"
    }

    signingConfigs {
        if (hasFixedKey) {
            create("fixed") {
                storeFile = rootProject.file(
                    signingProps.getProperty("storeFile", "signing/release.keystore")
                )
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias", "random-alarm")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            if (hasFixedKey) signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            isMinifyEnabled = false
            if (hasFixedKey) signingConfig = signingConfigs.getByName("fixed")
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
