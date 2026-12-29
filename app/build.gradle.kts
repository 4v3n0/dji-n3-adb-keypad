plugins { id("com.android.application") }

android {
    namespace = "dev.n3keypad"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.n3keypad"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
