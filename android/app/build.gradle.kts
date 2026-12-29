plugins { id("com.android.application") }

// Versioning: every GitHub Actions run gets a higher versionCode, so each new APK installs as an update.
// Local builds use build number 0. Keep this block identical in app/ and wear/.
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
val baseVersion = providers.gradleProperty("n3.version").get()

// Signing: CI signs every build with the same key (from repository secrets), so updates install
// over the previous version. Without the secrets (local builds, forks) the standard debug key is used.
val sharedKey: File? = System.getenv("N3_KEYSTORE")?.let { file(it) }

android {
    namespace = "dev.n3keypad"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.n3keypad"
        minSdk = 30 // wireless ADB pairing needs Android 11+
        targetSdk = 35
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
    packaging {
        resources { excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF" }
    }
}

dependencies {
    implementation("com.google.android.gms:play-services-wearable:18.1.0")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    // Same Bouncy Castle family and version that libadb-android already uses.
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
}

/** Copies the watch APK from the same build into the phone app's assets as wear.apk. */
abstract class CopyWearApk : DefaultTask() {
    @get:InputFile abstract val apk: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun copy() {
        val dir = outputDir.get().asFile
        dir.deleteRecursively()
        dir.mkdirs()
        apk.get().asFile.copyTo(File(dir, "wear.apk"), overwrite = true)
    }
}

val copyWearApk = tasks.register<CopyWearApk>("copyWearApk") {
    dependsOn(":wear:assembleDebug")
    apk.set(project(":wear").layout.buildDirectory.file("outputs/apk/debug/wear-debug.apk"))
    outputDir.set(layout.buildDirectory.dir("generated/wearApk"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyWearApk, CopyWearApk::outputDir)
    }
}
