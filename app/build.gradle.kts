import java.net.URL
import java.util.UUID
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.minerunner.mobileai"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.minerunner.mobileai"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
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

val modelUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
val modelAssetDir = file("src/main/assets/model-small-en-us-0.15")

val downloadVoskModel by tasks.registering {
    outputs.dir(modelAssetDir)
    doLast {
        if (modelAssetDir.resolve("am").exists()) {
            println("Vosk model already present, skipping download.")
            return@doLast
        }
        val zipFile = layout.buildDirectory.file("vosk-model.zip").get().asFile
        println("Downloading Vosk voice model (~40 MB), one-time...")
        zipFile.parentFile.mkdirs()
        URL(modelUrl).openStream().use { input ->
            zipFile.outputStream().use { input.copyTo(it) }
        }
        modelAssetDir.mkdirs()
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val relative = entry.name.substringAfter("vosk-model-small-en-us-0.15/")
                if (relative.isBlank()) continue
                val outFile = modelAssetDir.resolve(relative)
                outFile.parentFile.mkdirs()
                zip.getInputStream(entry).use { input ->
                    outFile.outputStream().use { input.copyTo(it) }
                }
            }
        }
        val uuidFile = modelAssetDir.resolve("uuid")
        if (!uuidFile.exists()) {
            uuidFile.writeText(UUID.randomUUID().toString())
            println("Generated missing model uuid file.")
        }
        println("Model assets: " + modelAssetDir.listFiles()?.joinToString(", ") { it.name })
        zipFile.delete()
        println("Vosk model bundled into app assets.")
    }
}

val arabicModelUrl = "https://github.com/slaviboy/VideoSubtitles-speech-models/releases/download/vosk-ar-v1/vosk-model-small-ar-0.3.zip"
val arabicModelAssetDir = file("src/main/assets/model-small-ar-0.3")

val downloadVoskArabicModel by tasks.registering {
    outputs.dir(arabicModelAssetDir)
    doLast {
        if (arabicModelAssetDir.resolve("am").exists()) {
            println("Arabic Vosk model already present, skipping download.")
            return@doLast
        }
        val zipFile = layout.buildDirectory.file("vosk-model-ar.zip").get().asFile
        println("Downloading Arabic Vosk voice model (~104 MB), one-time...")
        zipFile.parentFile.mkdirs()
        URL(arabicModelUrl).openStream().use { input ->
            zipFile.outputStream().use { input.copyTo(it) }
        }
        arabicModelAssetDir.mkdirs()
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val relative = entry.name.substringAfter("vosk-model-small-ar-0.3/")
                if (relative.isBlank()) continue
                val outFile = arabicModelAssetDir.resolve(relative)
                outFile.parentFile.mkdirs()
                zip.getInputStream(entry).use { input ->
                    outFile.outputStream().use { input.copyTo(it) }
                }
            }
        }
        val uuidFile = arabicModelAssetDir.resolve("uuid")
        if (!uuidFile.exists()) {
            uuidFile.writeText(UUID.randomUUID().toString())
            println("Generated missing arabic model uuid file.")
        }
        println("Arabic model assets: " + arabicModelAssetDir.listFiles()?.joinToString(", ") { it.name })
        zipFile.delete()
        println("Arabic Vosk model bundled into app assets.")
    }
}

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(downloadVoskModel)
    dependsOn(downloadVoskArabicModel)
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
}
