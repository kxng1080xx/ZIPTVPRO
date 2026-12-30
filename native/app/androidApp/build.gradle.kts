plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The channel-logo index the web app ships (public/channel-logos.json), packaged as an asset.
val copyLogoIndex by tasks.registering(Copy::class) {
    from(rootProject.file("../../public/channel-logos.json"))
    into(layout.buildDirectory.dir("generated/ziptvAssets"))
}


// TMDB read token from the repo's .env (same as v9's vite build), packaged as a resource.
val writeTmdbToken by tasks.registering {
    val out = layout.buildDirectory.file("generated/ziptvAssets/tmdb.token")
    outputs.file(out)
    doLast {
        val env = rootProject.file("../../.env")
        val token = if (env.exists()) env.readLines().firstOrNull { it.trim().startsWith("TMDB_TOKEN") }
            ?.substringAfter('=')?.trim()?.removeSurrounding("\"") ?: "" else ""
        out.get().asFile.apply { parentFile.mkdirs(); writeText(token) }
    }
}

android {
    namespace = "com.ziptv.app"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.iptv.player.zero" // = v9: v10 installs over v9 (same debug signing key)
        minSdk = 22 // Fire OS 5 (Android 5.1)
        targetSdk = 36
        versionName = providers.gradleProperty("ziptv.version").get()
        versionCode = providers.gradleProperty("ziptv.versionCode").get().toInt()
        // -Pziptv.abis=armeabi-v7a -> one-ABI APK, e.g. for sideloading onto a Fire TV stick; -Pziptv.abis=x86 for a
        // 32-bit x86 emulator. No x86 by default: the release doesn't build the core for it, and with VLC's x86 libs
        // still in the APK an x86 device would pick x86 and crash without the core.
        ndk { abiFilters += (providers.gradleProperty("ziptv.abis").orNull?.split(",")
            ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64")) }
    }

    sourceSets["main"].apply {
        java.srcDir("../shared/kotlin")
        assets.srcDir(layout.buildDirectory.dir("generated/ziptvAssets"))
    }

    buildTypes {
        release {
            isMinifyEnabled = false // ponytail: no R8 yet; JNA/uniffi need keep rules before enabling
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true // Fire OS 5: Java 8+ APIs (forEach, newKeySet, toPath) are API 24+
    }
    buildFeatures { compose = true }
    packaging { jniLibs { useLegacyPackaging = true } }
}

kotlin { jvmToolchain(17) }

tasks.named("preBuild") { dependsOn(copyLogoIndex, writeTmdbToken) }

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5") // _nio: AppModel uses File.toPath
    val bom = platform("androidx.compose:compose-bom:2025.06.00") // newer BOMs need AGP 9.1+
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.webkit:webkit:1.12.1") // web tabs: a script in every frame (fullscreen video controls)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("io.coil-kt.coil3:coil-compose:3.2.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.2.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0") // built-in movie/series sources
    // Anime sources (JS plugins): Nuvio's QuickJS build, which has all four ABIs incl. the 32-bit Fire TV ones.
    implementation(files("libs/quickjs-kt-android-1.0.5-nuvio.aar"))
    implementation("com.fleeksoft.ksoup:ksoup:0.2.6")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    implementation("org.videolan.android:libvlc-all:3.6.5")
    // Second engine for 4K / HDR / Dolby Vision (HybridPlayer). 1.8 is the last Media3 for Android 5 (Fire OS 5);
    // Jellyfin's FFmpeg decoder (same Media3 version) decodes TrueHD / DTS where the TV can't take them as passthrough.
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1")
}
