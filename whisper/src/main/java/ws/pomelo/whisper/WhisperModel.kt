package ws.pomelo.whisper

/**
 * The whisper.cpp models (5-bit quantized, multilingual). Bigger = more accurate and slower.
 * Tiny ships inside the APK ([isBundled]); the others are downloaded. Only one downloaded model is
 * kept on the device: installing one deletes the others.
 */
enum class WhisperModel(
    val displayName: String,
    val sizeBytes: Long,
    internal val fileName: String,
    internal val sha256: String,
    val isBundled: Boolean = false,
) {
    // Bundled by the downloadBundledModel task in build.gradle.kts (keep the hash in sync).
    TINY("Tiny", 32_152_673L, "ggml-tiny-q5_1.bin", "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7", isBundled = true),
    BASE("Base", 59_707_625L, "ggml-base-q5_1.bin", "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"),
    SMALL("Small", 190_085_487L, "ggml-small-q5_1.bin", "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb");

    internal val url get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$fileName"
}
