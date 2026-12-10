import java.net.URL
import java.net.URI
import java.net.HttpURLConnection

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.secrets)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.vlessok.app"
    minSdk = 26
    targetSdk = 34
    versionCode = 2
    versionName = "1.1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    ndk {
      abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
    }
  }

  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  packaging {
    jniLibs {
      useLegacyPackaging = true
    }
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
}

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation("com.zaneschepke:hevtunnel:1.0.1")
  // implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  // implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.roborazzi)
  testImplementation(libs.roborazzi.compose)
  testImplementation(libs.roborazzi.junit.rule)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}

tasks.register<Exec>("getLogs") {
    commandLine("adb", "logcat", "-d", "-t", "200")
}

tasks.register("downloadSingBox") {
    notCompatibleWithConfigurationCache("Uses non-serializable Gradle script references and downloads external assets.")
    doLast {
        val version = "1.14.8"
        val stampDir = file(".core-versions")
        stampDir.mkdirs()
        val archMap = mapOf(
            "arm64" to "arm64-v8a",
            "arm" to "armeabi-v7a",
            "amd64" to "x86_64",
            "386" to "x86"
        )

        for ((singBoxArch, androidAbi) in archMap) {
            val urlString = "https://github.com/SagerNet/sing-box/releases/download/v$version/sing-box-$version-android-$singBoxArch.tar.gz"
            val destFile = file("build/tmp/sing-box-$version-$singBoxArch.tar.gz")
            val targetJniFile = file("src/main/jniLibs/$androidAbi/libsing-box.so")
            val stampFile = file(".core-versions/sing-box-$androidAbi.txt")
            val isVersionCurrent = stampFile.exists() && stampFile.readText().trim() == version

            // Clean up any leftover extracted directories from previous tarTree copies
            targetJniFile.parentFile.listFiles()?.forEach { child ->
                if (child.isDirectory && child.name.startsWith("sing-box-")) {
                    child.deleteRecursively()
                }
            }

            if (isVersionCurrent && targetJniFile.exists() && targetJniFile.length() > 10_000_000) {
                println("Cached sing-box $version binary for $androidAbi already exists, skipping download.")
                continue
            }

            try {
                println("Downloading sing-box $version for $androidAbi from $urlString ...")
                destFile.parentFile.mkdirs()

                val url = URI(urlString).toURL()
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 60000
                conn.instanceFollowRedirects = true
                if (conn.responseCode !in 200..299) {
                    println("Warning: HTTP ${conn.responseCode} for $urlString")
                    continue
                }
                conn.inputStream.use { input ->
                    destFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }

                println("Extracting $androidAbi binary from tar.gz ...")
                targetJniFile.parentFile.mkdirs()
                copy {
                    includeEmptyDirs = false
                    from(tarTree(resources.gzip(destFile))) {
                        include("**/sing-box")
                        eachFile {
                            path = "libsing-box.so"
                        }
                    }
                    into(targetJniFile.parentFile)
                }
                stampFile.writeText(version)
                println("Successfully extracted and placed jniLibs/$androidAbi/libsing-box.so ($version)!")
            } catch (e: Exception) {
                println("Warning: Failed to download or extract sing-box-$androidAbi: ${e.message}")
            }
        }

        // Ensure assets directory is clean of huge binaries to prevent APK bloat
        val assetsDir = file("src/main/assets")
        if (assetsDir.exists()) {
            assetsDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("sing-box")) {
                    f.delete()
                    println("Cleaned binary from assets: ${f.name}")
                }
            }
        }
    }
}

tasks.register("downloadXray") {
    notCompatibleWithConfigurationCache("Uses non-serializable Gradle script references and downloads external assets.")
    doLast {
        val version = "26.11.9"
        val stampDir = file(".core-versions")
        stampDir.mkdirs()
        val geoStampFile = file(".core-versions/xray-geo.txt")
        var copiedGeoAssets = geoStampFile.exists() && geoStampFile.readText().trim() == version &&
            file("src/main/assets/geoip.dat").exists() && file("src/main/assets/geosite.dat").exists()

        val abiCandidates = linkedMapOf(
            "arm64-v8a" to listOf("Xray-android-arm64-v8a.zip"),
            "x86_64" to listOf("Xray-android-amd64.zip", "Xray-android-x86_64.zip"),
            "armeabi-v7a" to listOf("Xray-android-arm32-v7a.zip", "Xray-android-armeabi-v7a.zip"),
            "x86" to listOf("Xray-android-386.zip", "Xray-android-x86.zip")
        )

        val assetsDir = file("src/main/assets")

        for ((androidAbi, archiveNames) in abiCandidates) {
            val targetJniFile = file("src/main/jniLibs/$androidAbi/libxray.so")
            val stampFile = file(".core-versions/xray-$androidAbi.txt")
            val isVersionCurrent = stampFile.exists() && stampFile.readText().trim() == version

            if (isVersionCurrent && targetJniFile.exists() && targetJniFile.length() > 10_000_000 && copiedGeoAssets) {
                println("Cached Xray $version binary for $androidAbi already exists, skipping download.")
                continue
            }

            var downloadedArchive: java.io.File? = null
            for (archiveName in archiveNames) {
                val urlString = "https://github.com/XTLS/Xray-core/releases/download/v$version/$archiveName"
                val destFile = file("build/tmp/$version-$archiveName")
                if (destFile.exists() && destFile.length() > 5_000_000) {
                    downloadedArchive = destFile
                    break
                }
                try {
                    println("Trying Xray-core v$version for $androidAbi from $urlString ...")
                    destFile.parentFile.mkdirs()

                    val url = URI(urlString).toURL()
                    val conn = url.openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000
                    conn.readTimeout = 60000
                    conn.instanceFollowRedirects = true
                    if (conn.responseCode !in 200..299) {
                        println("Note: HTTP ${conn.responseCode} for $archiveName")
                        continue
                    }
                    conn.inputStream.use { input ->
                        destFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                    downloadedArchive = destFile
                    break
                } catch (e: Exception) {
                    println("Note: Failed $archiveName for $androidAbi: ${e.message}")
                }
            }

            if (downloadedArchive == null) {
                println("Info: No Xray-core v$version binary published for $androidAbi; continuing.")
                continue
            }

            try {
                println("Extracting libxray.so for $androidAbi ...")
                targetJniFile.parentFile.mkdirs()
                copy {
                    includeEmptyDirs = false
                    from(zipTree(downloadedArchive)) {
                        include("xray", "**/xray")
                        eachFile {
                            path = "libxray.so"
                        }
                    }
                    into(targetJniFile.parentFile)
                }
                stampFile.writeText(version)

                if (!copiedGeoAssets) {
                    assetsDir.mkdirs()
                    copy {
                        includeEmptyDirs = false
                        from(zipTree(downloadedArchive)) {
                            include("geoip.dat", "geosite.dat")
                        }
                        into(assetsDir)
                    }
                    geoStampFile.writeText(version)
                    copiedGeoAssets = true
                }
                println("Successfully extracted jniLibs/$androidAbi/libxray.so ($version)!")
            } catch (e: Exception) {
                println("Warning: Failed to extract Xray-$androidAbi: ${e.message}")
            }
        }
    }
}

tasks.named("preBuild") {
    dependsOn("downloadSingBox")
    dependsOn("downloadXray")
}
