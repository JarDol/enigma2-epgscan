plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val apkVariant = providers.gradleProperty("apkVariant").orElse("universal").get()
require(apkVariant in setOf("exo", "vlc32", "vlc64", "universal")) { "Unknown APK variant: $apkVariant" }

android {
    namespace = "pl.jardol.e2stream"
    compileSdk = 36

    defaultConfig {
        applicationId = "pl.jardol.e2stream"
        minSdk = 23
        targetSdk = 35
        versionCode = 319
        versionName = "0.18.112-beta.4"
        buildConfigField("boolean", "WAKE_DIAGNOSTICS", versionName!!.contains("-beta.").toString())
        // opcje testowe (np. Test EIT) tylko w betach
        buildConfigField("boolean", "BETA", versionName!!.contains("-beta.").toString())
        buildConfigField("String", "APK_VARIANT", "\"$apkVariant\"")
        buildConfigField("boolean", "HAS_VLC", (apkVariant != "exo").toString())
        resValue("bool", "sleep_accessibility_test_enabled", "false")
        when (apkVariant) {
            "vlc32" -> ndk { abiFilters += "armeabi-v7a" }
            "vlc64" -> ndk { abiFilters += "arm64-v8a" }
            "universal" -> ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
        }
    }

    if (apkVariant == "exo") {
        packaging.jniLibs.excludes += setOf("**/libvlc.so", "**/libvlcjni.so", "**/libc++_shared.so")
    }

    buildFeatures {
        buildConfig = true
    }

    // Stały klucz w repo => każda kolejna wersja instaluje się jako aktualizacja.
    signingConfigs {
        create("shared") {
            storeFile = rootProject.file("keystore/e2stream.jks")
            storePassword = "e2stream"
            keyAlias = "e2stream"
            keyPassword = "e2stream"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("shared")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric's Conscrypt shadow accesses InetAddress during TLS handshakes on Java 17.
        unitTests.all { it.jvmArgs("--add-opens=java.base/java.net=ALL-UNNAMED") }
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
        disable += "UnsafeOptInUsageError"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.protobuf:protobuf-javalite:3.25.5")
    implementation("com.madgag.spongycastle:bcpkix-jdk15on:1.58.0.0")
    val media3 = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.core:core:1.13.1")
    // programowy dekoder MP2 (dźwięk MPEG Layer II) dla urządzeń bez sprzętowego, np. Mi Box 4
    implementation("com.googlecode.soundlibs:jlayer:1.0.1.4")
    // drugi silnik odtwarzania (wybór w ustawieniach odbiornika), LGPL 2.1+
    implementation("org.videolan.android:libvlc-all:3.6.5")
}
