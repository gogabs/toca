import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val media3 = "1.9.0"
val ciRun = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0

android {
    namespace = "app.toca"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.toca"
        minSdk = 29
        targetSdk = 34
        versionCode = ciRun + 100
        versionName = "1.2.$ciRun"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        create("toca") {
            storeFile = rootProject.file("toca.keystore")
            storePassword = "tocaplayer"
            keyAlias = "toca"
            keyPassword = "tocaplayer"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("toca")
        }
        debug {
            signingConfig = signingConfigs.getByName("toca")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

    // O yt-dlp roda como executável a partir da pasta de libs nativas.
    packaging { jniLibs { useLegacyPackaging = true } }

    lint { abortOnError = false }
    testOptions { unitTests { isIncludeAndroidResources = true } }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // Decoders extras via FFmpeg (WMA, ALAC, etc.). Carregado por reflexão; se falhar, o ExoPlayer segue sem ele.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:$media3+1")

    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1") {
        // O jar nativo é grande e vem de um mirror bloqueado aqui; os testes usam o modo gráfico LEGACY.
        exclude(group = "org.robolectric", module = "nativeruntime-dist-compat")
    }
    testImplementation("androidx.test:core:1.6.1")
}
