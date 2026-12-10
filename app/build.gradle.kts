plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The face model is fetched at build time (OpenCV's own Haar cascade, Apache 2.0).
val faceAssetsDir = layout.buildDirectory.dir("generated/faceassets")

val downloadFaceModel by tasks.registering {
    val outFile = faceAssetsDir.get().file("haarcascade_frontalface_default.xml").asFile
    outputs.file(outFile)
    doLast {
        if (!outFile.exists() || outFile.length() < 1000L) {
            try {
                outFile.parentFile.mkdirs()
                java.net.URL(
                    "https://raw.githubusercontent.com/opencv/opencv/4.10.0/data/haarcascades/haarcascade_frontalface_default.xml"
                ).openStream().use { input -> outFile.outputStream().use { input.copyTo(it) } }
            } catch (e: Exception) {
                outFile.delete()
                logger.warn("Could not download the face model: ${e.message}")
            }
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(downloadFaceModel) }

android {
    namespace = "com.haris.clipai"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.haris.clipai"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.4.0"

        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.media3.common.util.UnstableApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api"
        )
    }

    sourceSets {
        getByName("main") { assets.srcDir(faceAssetsDir) }
    }

    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.navigation:navigation-compose:2.7.7")

    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Video preview (Phase 1). Export/processing libraries are added in later phases.
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")
    implementation("androidx.media3:media3-common:1.3.1")
    implementation("androidx.media3:media3-effect:1.3.1")
    implementation("androidx.media3:media3-transformer:1.3.1")

    implementation("org.opencv:opencv:4.10.0")
}
