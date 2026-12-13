import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val productVersion = System.getenv("SINGVERSE_VERSION") ?: "0.0.0"
check(productVersion.matches(Regex("(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)"))) { "SINGVERSE_VERSION must be M.m.p" }
val versionParts = productVersion.split('.').map { it.toLong() }
check(versionParts[0] <= 2100 && versionParts[1] <= 999 && versionParts[2] <= 999) { "SINGVERSE_VERSION minor/patch must be <= 999" }
val productVersionCode = (versionParts[0] * 1_000_000 + versionParts[1] * 1_000 + versionParts[2]).coerceAtLeast(1L)
check(productVersionCode in 1..2_100_000_000L) { "SINGVERSE_VERSION produces an invalid Android versionCode" }
val releaseAbis = listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
val releaseRequested = gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }
val shipHubBaseUrl = providers.gradleProperty("shiphubBaseUrl").orElse("https://shiphub.zabox.top").get().trim()
val shipHubUri = requireNotNull(runCatching { URI(shipHubBaseUrl) }.getOrNull()) {
    "shiphubBaseUrl must be a valid HTTP(S) base URL"
}
check(shipHubUri.scheme in listOf("http", "https") && shipHubUri.host != null &&
    shipHubUri.userInfo == null && shipHubUri.query == null && shipHubUri.fragment == null &&
    (shipHubUri.port == -1 || shipHubUri.port in 1..65535)
) { "shiphubBaseUrl must be a valid HTTP(S) base URL" }

android {
    lint {
        checkReleaseBuilds = System.getenv("GITHUB_ACTIONS") != "true"
    }
    namespace = "com.mynora.singverse.tv"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.mynora.singverse.tv"
        minSdk = 21
        targetSdk = 35
        // Keep the explicit API 21–23 PNGs; do not replace them with small auto-rasterized vectors.
        vectorDrawables.generatedDensities()
        versionCode = productVersionCode.toInt()
        versionName = productVersion
        buildConfigField("String", "SHIPHUB_BASE_URL", "\"${shipHubUri.toASCIIString()}\"")
    }
    splits.abi {
        isEnable = releaseRequested
        reset()
        include(*releaseAbis.toTypedArray())
        isUniversalApk = false
    }
    if (providers.gradleProperty("singverseSignRelease").orNull == "true") {
        val signingValues = listOf("SINGVERSE_TV_KEYSTORE", "SINGVERSE_TV_STORE_PASSWORD", "SINGVERSE_TV_KEY_ALIAS", "SINGVERSE_TV_KEY_PASSWORD").associateWith { System.getenv(it) ?: error("Missing release signing environment: $it") }
        signingConfigs.create("production") {
            storeFile = file(signingValues.getValue("SINGVERSE_TV_KEYSTORE"))
            storePassword = signingValues.getValue("SINGVERSE_TV_STORE_PASSWORD")
            keyAlias = signingValues.getValue("SINGVERSE_TV_KEY_ALIAS")
            keyPassword = signingValues.getValue("SINGVERSE_TV_KEY_PASSWORD")
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("production")
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.tv:tv-material:1.0.0")
    implementation("dev.chrisbanes.haze:haze:1.6.10")
    testImplementation("junit:junit:4.13.2")
    // Supply a real JSONObject implementation for Android's local JVM tests.
    testImplementation("org.json:json:20180813")
}

// Production packages always use the durable release key from the release environment.
gradle.taskGraph.whenReady {
    if (allTasks.any { it.name in listOf("assembleRelease", "prepareTvRelease") }) {
        check(!System.getenv("SINGVERSE_VERSION").isNullOrBlank() && productVersion != "0.0.0") { "Release requires the version injected by Actions" }
        check(providers.gradleProperty("singverseSignRelease").orNull == "true") { "Configure release signing explicitly; debug keys cannot publish production updates" }
    }
}
tasks.register<Exec>("prepareTvRelease") {
    dependsOn("assembleRelease")
    workingDir(rootProject.projectDir)
    commandLine(listOf("python3", "scripts/prepare-release.py", "--platform", "tv",
        "--output", layout.buildDirectory.dir("tv-release").get().asFile.absolutePath) +
        releaseAbis.flatMap { abi -> listOf("--apk", layout.buildDirectory.file("outputs/apk/release/app-$abi-release.apk").get().asFile.absolutePath) })
}
