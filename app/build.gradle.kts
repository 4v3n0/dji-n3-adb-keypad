plugins { id("com.android.application") }

android {
    namespace = "dev.n3keypad"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.n3keypad"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.google.android.gms:play-services-wearable:18.1.0")
}
