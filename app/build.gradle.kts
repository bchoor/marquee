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

android {
    // (the Kotlin package keeps the name of the code Marquee was built from)
    namespace = "com.notdxbi.dxbi.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bchoor.marquee"
        minSdk = 24
        targetSdk = 35
        // The version comes from the release tag (vMAJOR.MINOR.PATCH, passed in as MARQUEE_VERSION).
        // versionCode = 30000 + MAJOR*10000 + MINOR*100 + PATCH: above every build made in the
        // dx.bi fork (2.38.5 = 23805), so a release installs over them, and it rises with every cut.
        val version = (System.getenv("MARQUEE_VERSION") ?: "0.0.0").removePrefix("v")
        val (major, minor, patch) = version.split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        versionCode = 30000 + major * 10000 + minor * 100 + patch
        versionName = version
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
            // the emulator is x86
            ndk { abiFilters += listOf("armeabi-v7a", "x86", "x86_64") }
        }
        release {
            // Android TVs like the Bravia run 32-bit ARM
            ndk { abiFilters += listOf("armeabi-v7a") }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signingValue("storeFile", "DXBI_TV_KEYSTORE") != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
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
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.26.5")
}
