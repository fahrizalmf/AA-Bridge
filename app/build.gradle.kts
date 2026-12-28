import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Declared here as well as in settings.gradle.kts, so the app module finds NewPipe Extractor on JitPack even
// when only the app folder was updated. With repositories in the module, Gradle uses these for it.
repositories {
    google()
    mavenCentral()
    maven("https://jitpack.io")
}

/** Release signing comes from the gitignored keystore.properties. Without it, release builds come out unsigned. */
val releaseKeys = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { file ->
    Properties().apply { file.inputStream().use { load(it) } }
}

/** Short commit this build was made from, written to the diagnostic log. */
fun gitSha(): String = runCatching {
    providers.exec { commandLine("git", "rev-parse", "--short=10", "HEAD") }.standardOutput.asText.get().trim()
}.getOrDefault("unknown")

android {
    namespace = "dev.caraalink"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.alimorgaan.aabridge"
        minSdk = 29
        targetSdk = 34
        // On GitHub Actions every build counts up (100 + run number), so the in-app updater (OTA) can tell a
        // newer build from the one installed; a local build stays 9.
        val ciRun = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        versionCode = if (ciRun != null) 100 + ciRun else 9
        versionName = if (ciRun != null) "1.5.0-fz16 (build ${100 + ciRun})" else "1.5.0-fz16"
        // The repo the updater looks for new builds in: the one this build came from (owner/name).
        buildConfigField("String", "UPDATE_REPO", "\"${System.getenv("GITHUB_REPOSITORY") ?: ""}\"")
        buildConfigField("String", "GIT_SHA", "\"${gitSha()}\"")
        // Car-touchscreen control while mirroring needs an accessibility service. Play Protect's
        // "enhanced fraud protection" (Indonesia, Singapore, India, ...) refuses to install sideloaded
        // apps that declare one, so the normal builds leave it out; see the debugTouch build type.
        buildConfigField("boolean", "TOUCH_CONTROL", "false")
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    signingConfigs {
        // Committed on purpose (see .gitignore) so every debug build --
        // local, CI, anyone's machine -- signs with the same key. Without
        // this, each environment's auto-generated ~/.android/debug.keystore
        // differs, so swapping a locally-built APK for a CI-built one (or
        // vice versa) fails to install with INSTALL_FAILED_UPDATE_INCOMPATIBLE.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (releaseKeys != null) create("release") {
            storeFile = file(releaseKeys.getProperty("storeFile"))
            storePassword = releaseKeys.getProperty("storePassword")
            keyAlias = releaseKeys.getProperty("keyAlias")
            keyPassword = releaseKeys.getProperty("keyPassword")
        }
    }

    buildTypes {
        // ./gradlew assembleDebugTouch: debug plus the MirrorTouchService (src/debugTouch/AndroidManifest.xml).
        // Install it with `adb install`, which Play Protect's sideloading block does not cover.
        create("debugTouch") {
            initWith(getByName("debug"))
            buildConfigField("boolean", "TOUCH_CONTROL", "true")
            matchingFallbacks += listOf("debug")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // NewPipe Extractor uses java.nio.file APIs Android only has from API 33 (see its README).
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        resources {
            // Duplicates from jsoup / rhino / protobuf jars.
            excludes += setOf(
                "META-INF/README.md", "META-INF/CHANGES", "META-INF/COPYRIGHT",
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/versions/9/module-info.class",
            )
        }
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":protocol"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // YouTube player on the car screen: NewPipe Extractor finds the streams, ExoPlayer plays them
    // (same pairing and versions as the NewPipe app, whose YoutubeHttpDataSource we reuse).
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    // YouTube website on the car in dark mode (algorithmic darkening for pages without their own dark style).
    implementation("androidx.webkit:webkit:1.10.0")
    // Lets HotspotControl reach the tethering service (switching the phone's hotspot; LSPosed, Apache-2.0).
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:4.3")
    implementation("com.google.android.exoplayer:exoplayer-core:2.19.1")
    implementation("com.google.android.exoplayer:exoplayer-dash:2.19.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.0.4")

    testImplementation("junit:junit:4.13.2")
    // Unit tests run on the JVM, where Android's org.json is only a stub that throws: use the real one there.
    testImplementation("org.json:json:20240303")
    testImplementation("org.mockito:mockito-core:5.11.0")
}
