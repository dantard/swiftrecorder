package ws.pomelo.whisper

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** The Whisper model file: where it lives, and downloading it (resumable, checksum-verified). */
internal object ModelStore {

    private const val TAG = "WhisperModel"

    // whisper.cpp's quantized "tiny" model: fastest and smallest, least accurate.
    // Others (same URL pattern): ggml-base-q5_1.bin (60 MB), ggml-small-q5_1.bin (190 MB).
    private const val NAME = "ggml-tiny-q5_1.bin"
    private const val URL_STRING = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$NAME"
    private const val SHA256 = "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"
    const val SIZE_BYTES = 32_152_673L

    fun file(context: Context) = File(File(context.filesDir, "whisper"), NAME)

    /** Returns the model, downloading it first if needed. Not thread-safe: call from one thread. */
    fun ensure(context: Context, cancelled: AtomicBoolean): File {
        val model = file(context)
        if (model.isFile) return model
        model.parentFile!!.mkdirs()
        val partial = File(model.path + ".part")

        download(partial, cancelled)
        if (sha256(partial) != SHA256) {
            partial.delete()
            throw IOException("Downloaded model is corrupt")
        }
        if (!partial.renameTo(model)) throw IOException("Could not install the model")
        // Drop any other model left over from a previous version.
        model.parentFile!!.listFiles()?.filter { it != model }?.forEach { it.delete() }
        Log.i(TAG, "Model installed: ${model.length()} bytes")
        return model
    }

    /** Downloads into [partial], continuing an earlier interrupted download when possible. */
    private fun download(partial: File, cancelled: AtomicBoolean) {
        val existing = if (partial.isFile) partial.length() else 0L
        if (existing == SIZE_BYTES) return

        val connection = URL(URL_STRING).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            if (existing > 0) connection.setRequestProperty("Range", "bytes=$existing-")
            val code = connection.responseCode
            val append = code == HttpURLConnection.HTTP_PARTIAL
            if (code != HttpURLConnection.HTTP_OK && !append) throw IOException("Model download failed: HTTP $code")
            Log.i(TAG, if (append) "Resuming model download at $existing bytes" else "Downloading model")

            connection.inputStream.use { input ->
                FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        if (cancelled.get()) throw IOException("Cancelled")
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        if (partial.length() != SIZE_BYTES) {
            if (partial.length() > SIZE_BYTES) partial.delete()
            throw IOException("Model download incomplete")
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
