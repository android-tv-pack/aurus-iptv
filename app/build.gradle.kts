import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.android_tv_pack.aurus"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
        targetSdk = 34
        versionCode = 38
        versionName = "0.38-beta"
    }
    // The release key is not in the repository. Without it (AURUS_SIGNING names its properties file) a build has
    // another id and the debug key of the computer it is made on, and installs beside a released one.
    val keyFile = file(System.getenv("AURUS_SIGNING") ?: (System.getProperty("user.home") + "/.aurus-signing/signing.properties"))
    if (keyFile.exists()) signingConfigs.create("aurus") {
        val p = Properties().apply { keyFile.inputStream().use { load(it) } }
        storeFile = file(p.getProperty("storeFile")); storePassword = p.getProperty("storePassword")
        keyAlias = p.getProperty("keyAlias"); keyPassword = p.getProperty("storePassword")
    }
    buildTypes { release { isMinifyEnabled = false } }
    flavorDimensions += "id"
    productFlavors {
        create("aurus") {
            dimension = "id"
            applicationId = "io.github.android_tv_pack.aurus"
            // (without the release key: another id, so that such a copy never takes the released app's place)
            if (keyFile.exists()) signingConfig = signingConfigs.getByName("aurus")
            else { applicationIdSuffix = ".dev"; signingConfig = signingConfigs.getByName("debug") }
            buildConfigField("boolean", "MOVER", "false")
        }
        // the last version under the app's first id: it installs the new app and hands the settings over (see Move)
        create("mover") {
            dimension = "id"
            applicationId = "app.hermes.channels"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "MOVER", "true")
        }
    }
    buildFeatures { buildConfig = true }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.11.0-beta01")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.0-beta01")
    // channels that are sent as DASH (.mpd), Smooth Streaming or RTSP: without these the player has no reader for them
    implementation("androidx.media3:media3-exoplayer-dash:1.11.0-beta01")
    implementation("androidx.media3:media3-exoplayer-smoothstreaming:1.11.0-beta01")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.11.0-beta01")
    testImplementation("junit:junit:4.13.2")
}
