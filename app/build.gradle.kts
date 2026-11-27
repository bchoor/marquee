import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing: keystore.properties (not in git) or the DXBI_TV_KEYSTORE* environment variables in CI.
// It's the key Marquee has always been signed with, so a new build installs over the one on the TV.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? = keystoreProps.getProperty(key) ?: System.getenv(env)

// The version is version.txt (MAJOR.MINOR.PATCH), the same as the release tag (v0.1.0). The version code
// starts above every build made in the dx.bi fork (2.38.5 = 23805), so a release installs over those
val marqueeVersion = rootProject.file("version.txt").readText().trim()
val (vMajor, vMinor, vPatch) = marqueeVersion.split(".").map { it.toInt() }

// Release tasks build one APK per processor (see splits below)
val releaseSplits = gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }

android {
    // (the Kotlin package keeps the name of the code Marquee was built from)
    namespace = "com.notdxbi.dxbi.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bchoor.marquee"
        minSdk = 24
        targetSdk = 35
        versionCode = 30000 + vMajor * 10000 + vMinor * 100 + vPatch
        versionName = marqueeVersion
        // TMDB and Trakt app keys, from GitHub secrets (or keystore.properties locally); empty switches those rows off
        buildConfigField("String", "TMDB_TOKEN", "\"${signingValue("tmdbToken", "TMDB_TOKEN").orEmpty()}\"")
        buildConfigField("String", "TRAKT_CLIENT_ID", "\"${signingValue("traktClientId", "TRAKT_CLIENT_ID").orEmpty()}\"")
        buildConfigField("String", "TRAKT_CLIENT_SECRET", "\"${signingValue("traktClientSecret", "TRAKT_CLIENT_SECRET").orEmpty()}\"")
    }
    buildFeatures { buildConfig = true }

    // Two builds of the same app (same id and key, so either installs over the other):
    //   full  everything, for our own TVs and the GitHub releases
    //   play  the Google Play build: no NewPipe trailers, no movielib, no home-network defaults, TVs only
    flavorDimensions += "store"
    productFlavors {
        create("full") {
            dimension = "store"
            isDefault = true
            buildConfigField("boolean", "PLAY", "false")
            buildConfigField("String", "EMBY_DEFAULT", "\"http://192.0.2.10:8096\"")
            buildConfigField("String", "movielib_DEFAULT", "\"https://movielib.home.example.example.com\"")
            buildConfigField("String", "LIVE_PLAYLIST", "\"https://n8n.home.example.example.com/webhook/iptv/playlist.m3u\"")
            buildConfigField("String", "LIVE_EPG", "\"https://n8n.home.example.example.com/webhook/iptv/epg.xml.gz\"")
        }
        create("play") {
            dimension = "store"
            buildConfigField("boolean", "PLAY", "true")
            buildConfigField("String", "EMBY_DEFAULT", "\"\"")
            buildConfigField("String", "movielib_DEFAULT", "\"\"")
            buildConfigField("String", "LIVE_PLAYLIST", "\"\"")
            buildConfigField("String", "LIVE_EPG", "\"\"")
        }
    }

    signingConfigs {
        create("release") {
            val store = signingValue("storeFile", "DXBI_TV_KEYSTORE")
            if (store != null) {
                storeFile = rootProject.file(store)
                storePassword = signingValue("storePassword", "DXBI_TV_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "DXBI_TV_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "DXBI_TV_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // the emulator is x86 (left off while the release splits are on: the two can't be set together)
            if (!releaseSplits) ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64") }
        }
        release {
            // one APK per processor (splits below), so each carries only its own native code
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signingValue("storeFile", "DXBI_TV_KEYSTORE") != null) signingConfig = signingConfigs.getByName("release")
        }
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // the player
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    // DTS and TrueHD decoded in software, so all channels reach the live Dolby Digital encoder
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // posters and backdrops
    implementation("io.coil-kt.coil3:coil:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    // the sign-in QR code, drawn on the TV
    implementation("com.google.zxing:core:3.5.3")
    // trailers in Marquee's own player: the YouTube trailer's video and sound addresses
    // (the full build only: the Play build opens trailers in YouTube's own player)
    "fullImplementation"("com.github.teamnewpipe:NewPipeExtractor:v0.27.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.4")
}
