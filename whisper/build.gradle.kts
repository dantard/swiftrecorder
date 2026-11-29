// On-device transcription with whisper.cpp. Self-contained: the app only uses ws.pomelo.whisper.Whisper.
import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "ws.pomelo.whisper"
    compileSdk = 37
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 24
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // 64-bit only; elsewhere Whisper.isDeviceSupported() is false.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
            }
        }
    }

    buildFeatures {
        aidl = true // internal: the client talks to WhisperService in its own process
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

/**
 * The Tiny model ships inside the APK (so transcription works offline from the first note), but not
 * in git: it's downloaded once into build/ and checked against its SHA-256. Keep in sync with
 * WhisperModel.TINY.
 */
abstract class DownloadBundledModel : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Input abstract val fileName: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun download() {
        val target = outputDir.file(fileName).get().asFile
        if (target.isFile && sha(target) == sha256.get()) return
        val partial = File(target.path + ".part")
        URI(url.get()).toURL().openStream().use { input -> partial.outputStream().use { input.copyTo(it) } }
        check(sha(partial) == sha256.get()) { "Downloaded ${fileName.get()} has the wrong SHA-256" }
        check(partial.renameTo(target)) { "Could not move ${partial.name}" }
    }

    private fun sha(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

val downloadBundledModel = tasks.register<DownloadBundledModel>("downloadBundledModel") {
    fileName.set("ggml-tiny-q5_1.bin")
    url.set("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin")
    sha256.set("818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7")
    outputDir.set(layout.buildDirectory.dir("generated/bundledModel"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(downloadBundledModel, DownloadBundledModel::outputDir)
    }
}

dependencies {
    // WhisperBenchmark (src/androidTest): measures speed settings on a real phone.
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.junit)
}
