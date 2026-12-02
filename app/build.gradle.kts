plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.multistream.cam"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.multistream.cam"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    // Permanent signing key (encrypted). The password comes from the GitHub secret SIGNING_PASSWORD,
    // so every build has the same signature and updates install over the old version.
    val signingPassword = System.getenv("SIGNING_PASSWORD")?.takeIf { it.isNotBlank() }
    val keystoreFile = rootProject.file("signing/release.p12")
    if (signingPassword != null && keystoreFile.exists()) {
        signingConfigs.create("permanent") {
            storeFile = keystoreFile
            storeType = "PKCS12"
            storePassword = signingPassword
            keyAlias = "streaming"
            keyPassword = signingPassword
        }
    }
    val signing = signingConfigs.findByName("permanent") ?: signingConfigs.getByName("debug")

    buildTypes {
        debug {
            signingConfig = signing
        }
        release {
            isMinifyEnabled = false
            signingConfig = signing
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.google.mlkit:face-detection:16.1.7")
}
