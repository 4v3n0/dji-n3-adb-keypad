plugins { id("com.android.application") }

android {
    namespace = "dev.n3keypad.wear"
    compileSdk = 35
    defaultConfig {
        // Must match the phone app: Wear OS only delivers messages between apps
        // with the same application ID and signing key.
        applicationId = "dev.n3keypad"
        minSdk = 30
        targetSdk = 34
        versionCode = 6
        versionName = "0.6.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.google.android.gms:play-services-wearable:18.1.0")
}
