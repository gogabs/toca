import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val media3 = "1.9.0"
val ciRun = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0

// Vozes neurais offline: sherpa-onnx 1.13.8 é a última versão com o espeak-ng embutido
// (Piper e Kokoro precisam dele). O AAR não está no Maven, então baixamos da release oficial.
val sherpaVersion = "1.13.8"
val sherpaSha256 = "633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96"
val sherpaAar = file("libs/sherpa-onnx-$sherpaVersion.aar")
fun sha256(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
if (!sherpaAar.exists() || sha256(sherpaAar) != sherpaSha256) {
    sherpaAar.parentFile.mkdirs()
    val tmp = File(sherpaAar.path + ".part")
    URI("https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar")
        .toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
    check(sha256(tmp) == sherpaSha256) { "sherpa-onnx AAR com hash inesperado" }
    tmp.renameTo(sherpaAar)
}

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
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // Só a JNI do sherpa-onnx é usada; as APIs C/C++ ocupam espaço à toa.
            excludes += listOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        }
    }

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

    implementation(files(sherpaAar))
    implementation("org.apache.commons:commons-compress:1.27.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1") {
        // O jar nativo é grande e vem de um mirror bloqueado aqui; os testes usam o modo gráfico LEGACY.
        exclude(group = "org.robolectric", module = "nativeruntime-dist-compat")
    }
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.media3:media3-test-utils-robolectric:$media3")
}
