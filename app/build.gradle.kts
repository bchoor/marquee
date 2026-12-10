import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing: keystore.properties (not in git) or the MARQUEE_KEYSTORE* environment variables in CI.
// It's the key Marquee has always been signed with, so a new build installs over the one on the TV.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? = keystoreProps.getProperty(key) ?: System.getenv(env)

// A plain build value from the environment or keystore.properties; empty when neither has it
fun buildValue(env: String): String = (System.getenv(env) ?: keystoreProps.getProperty(env) ?: "").trim().replace("\"", "")

// Service keys baked in at build from CI secrets (MARQUEE_TMDB_KEY, MARQUEE_TRAKT_ID), stored masked as numbers so they are not a plain string in the APK (Keys.kt unmasks)
val keyMask = intArrayOf(0x5A, 0x13, 0xC7, 0x2E, 0x91, 0x6B, 0x3D, 0xE4)
fun maskedKey(env: String): String {
    val v = (System.getenv(env) ?: keystoreProps.getProperty(env) ?: "").trim().toByteArray()
    return "new int[]{" + v.mapIndexed { i, b -> (b.toInt() and 0xFF) xor keyMask[i % keyMask.size] }.joinToString(",") + "}"
}

// The version is version.txt (MAJOR.MINOR.PATCH), the same as the release tag (v0.1.0). The version code
// starts above every earlier build (2.38.5 = 23805), so a release installs over those
val marqueeVersion = rootProject.file("version.txt").readText().trim()
val (vMajor, vMinor, vPatch) = marqueeVersion.split(".").map { it.toInt() }

// Release tasks build one APK per processor (see splits below)
val releaseSplits = gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }

android {
    // (the Kotlin package keeps the name of the code Marquee was built from)
    namespace = "dev.icaruslab.marquee"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.icaruslab.marquee"
        minSdk = 24
        targetSdk = 35
        // 0.1.99 was the last code of the old formula (30000 + MAJOR*10000 + MINOR*100 + PATCH = 30199); from 0.1.100 on, PATCH has 3 digits
        versionCode = 30000 + vMajor * 1000000 + vMinor * 10000 + vPatch
        versionName = marqueeVersion
    }
    buildFeatures { buildConfig = true }
    defaultConfig {
        buildConfigField("int[]", "K_TMDB", maskedKey("MARQUEE_TMDB_KEY"))
        buildConfigField("int[]", "K_TRAKT_ID", maskedKey("MARQUEE_TRAKT_ID"))
    }

    // Two builds of the same app (same id and key, so either installs over the other):
    //   full  everything, for our own TVs and the GitHub releases
    //   play  the Google Play build: no NewPipe trailers, no downloads, no home-network defaults, TVs only
    flavorDimensions += "store"
    productFlavors {
        create("full") {
            dimension = "store"
            isDefault = true
            buildConfigField("boolean", "PLAY", "false")
            // home-network defaults come from the build's environment (CI variables), never from this file
            buildConfigField("String", "EMBY_DEFAULT", "\"${buildValue("MARQUEE_EMBY_DEFAULT")}\"")
            buildConfigField("String", "LIVE_PLAYLIST", "\"${buildValue("MARQUEE_LIVE_PLAYLIST")}\"")
            buildConfigField("String", "LIVE_EPG", "\"${buildValue("MARQUEE_LIVE_EPG")}\"")
        }
        create("play") {
            dimension = "store"
            buildConfigField("boolean", "PLAY", "true")
            buildConfigField("String", "EMBY_DEFAULT", "\"\"")
            buildConfigField("String", "LIVE_PLAYLIST", "\"\"")
            buildConfigField("String", "LIVE_EPG", "\"\"")
        }
    }

    signingConfigs {
        create("release") {
            val store = signingValue("storeFile", "MARQUEE_KEYSTORE")
            if (store != null) {
                storeFile = rootProject.file(store)
                storePassword = signingValue("storePassword", "MARQUEE_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "MARQUEE_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "MARQUEE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // the emulator is x86 (left off while the release splits are on: the two can't be set together)
            if (!releaseSplits) ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64") }
        }
        // Marquee Dev: the debug build as its own app (dev.icaruslab.marquee.dev), so a test build installs beside
        // Marquee on the Cube without replacing it. One fixed ID: every Dev build updates the same Dev app.
        // Its label comes from src/dev/res. assembleFullDev builds it; debug (the emulator tests) is unchanged.
        create("dev") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".dev"
            matchingFallbacks += listOf("debug")
        }
        release {
            // one APK per processor (splits below), so each carries only its own native code
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signingValue("storeFile", "MARQUEE_KEYSTORE") != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    // Marquee Dev carries the debug build's extras too (its sample add-ons and adb-openable pages)
    sourceSets.getByName("dev") {
        manifest.srcFile("src/debug/AndroidManifest.xml")
        assets.srcDir("src/debug/assets")
    }

    // Release builds come out as two APKs, one per processor: marquee-arm32 (armeabi-v7a, the Bravia and the
    // Fire TV Cube) and marquee-arm64 (arm64-v8a). Each holds only its own native code, so each is smaller than
    // one APK carrying both. Google Play gets an app bundle instead and sends each TV only its own code.
    // Splits can't sit beside the debug build's abiFilters, so they're on only when a release task runs.
    splits {
        abi {
            isEnable = releaseSplits
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // NewPipe (trailers) calls Java APIs Android 12 lacks, such as URLDecoder.decode(String, Charset):
        // desugaring supplies them, or every trailer lookup fails and falls back to YouTube's web player
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    // native code compressed in the APK: a smaller download
    packaging {
        jniLibs { useLegacyPackaging = true }
    }

    // release builds skip the lint check that runs before packaging (about 65 s per flavour on the Build
    // runner, measured 2026-12-02); lint still runs on its own with ./gradlew lint
    lint {
        checkReleaseBuilds = false
        // the 80 errors on main when lint joined CI (2026-12-03) are listed here; only new ones fail the Check workflow
        baseline = file("lint-baseline.xml")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    // the TV home screen's Continue watching row (Watch Next), WatchNext.kt
    implementation("androidx.tvprovider:tvprovider:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // the player
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    // DTS and TrueHD are decoded in software, so all channels reach the live Dolby Digital encoder:
    // Media3's FFmpeg extension (app/src/main/java/androidx/media3/decoder/ffmpeg) over our own small
    // FFmpeg build (native/ffmpeg/build.sh)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // posters and backdrops
    implementation("io.coil-kt.coil3:coil:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    // the app's own log: every Log call goes through Timber, LogFile.kt plants the logcat and the rotating file trees
    implementation("com.jakewharton.timber:timber:5.0.1")
    // the sign-in QR code, drawn on the TV
    implementation("com.google.zxing:core:3.5.3")
    // trailers in Marquee's own player: the YouTube trailer's video and sound addresses
    // (the full build only: the Play build opens trailers in YouTube's own player)
    "fullImplementation"("com.github.teamnewpipe:NewPipeExtractor:v0.27.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.4")
}
