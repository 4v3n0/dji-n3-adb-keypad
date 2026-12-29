plugins { id("com.android.application") }

// Versioning: every GitHub Actions run gets a higher versionCode, so each new APK installs as an update.
// Local builds use build number 0. Keep this block identical in app/ and wear/.
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
val baseVersion = providers.gradleProperty("n3.version").get()

// Signing: CI signs every build with the same key (from repository secrets), so updates install
// over the previous version. Without the secrets (local builds, forks) the standard debug key is used.
val sharedKey: File? = System.getenv("N3_KEYSTORE")?.let { file(it) }

android {
    namespace = "dev.n3keypad.wear"
    compileSdk = 35
    defaultConfig {
        // Must match the phone app: Wear OS only delivers messages between apps
        // with the same application ID and signing key.
        applicationId = "dev.n3keypad"
        minSdk = 30
        targetSdk = 34
        versionCode = 100 + buildNumber // above every earlier build (last manual one was 9)
        versionName = "$baseVersion.$buildNumber"
    }
    signingConfigs {
        if (sharedKey != null) create("shared") {
            storeFile = sharedKey
            storePassword = System.getenv("N3_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("N3_KEY_ALIAS")
            keyPassword = System.getenv("N3_KEY_PASSWORD")
        }
    }
    buildTypes {
        getByName("debug") {
            if (sharedKey != null) signingConfig = signingConfigs.getByName("shared")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.google.android.gms:play-services-wearable:18.1.0")
}
