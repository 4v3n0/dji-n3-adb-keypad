plugins { id("com.android.application") }

android {
    namespace = "dev.n3keypad"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.n3keypad"
        minSdk = 30 // wireless ADB pairing needs Android 11+
        targetSdk = 35
        versionCode = 3
        versionName = "0.3.0"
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
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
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
