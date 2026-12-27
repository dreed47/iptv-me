import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val local = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

// One number for the app and the settings server. 0.18 is code 19, 0.19 is code 20, 1.0 is code 101.
val version = rootProject.file("server/VERSION").readText().trim()
val code = version.split(".").map { it.toInt() }.let { (major, minor) -> major * 100 + minor + 1 }

// The key that signs releases stays outside the project. release.sh makes this file's path known.
val signing = Properties().apply {
    System.getenv("IPTV_ME_SIGNING")?.let { path -> file(path).inputStream().use { load(it) } }
}

android {
    namespace = "io.github.dreed47.iptvme"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "io.github.dreed47.iptvme"
        minSdk = 28
        targetSdk = 36
        versionCode = code
        versionName = version
    }
    signingConfigs {
        if (signing.isNotEmpty()) create("release") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("storePassword")
        }
    }
    buildTypes {
        // A release holds nothing from local.properties. Everyone types their own server address.
        release {
            signingConfig = signingConfigs.findByName("release")
            buildConfigField("String", "SERVER", "\"\"")
            buildConfigField("String", "UPDATE_FEED", "\"https://api.github.com/repos/dreed47/iptv-me/releases/latest\"")
            buildConfigField("String", "UPDATE_FILES", "\"https://github.com/dreed47/iptv-me/releases/download/\"")
        }
        // For testing an update without publishing one, iptv.updates names a server with /latest and /files/.
        debug {
            val updates = local.getProperty("iptv.updates")
            buildConfigField("String", "SERVER", "\"${local.getProperty("iptv.server", "")}\"")
            buildConfigField("String", "UPDATE_FEED", "\"${updates?.plus("/latest") ?: "https://api.github.com/repos/dreed47/iptv-me/releases/latest"}\"")
            buildConfigField("String", "UPDATE_FILES", "\"${updates?.plus("/files/") ?: "https://github.com/dreed47/iptv-me/releases/download/"}\"")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
