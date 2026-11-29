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

/** The Whisper model file: where it lives, and installing it (copied from the APK, or downloaded). */
internal object ModelStore {

    private const val TAG = "WhisperModel"

    fun file(context: Context, model: WhisperModel) = File(File(context.filesDir, "whisper"), model.fileName)

    /** Returns [model]'s file, downloading it first if needed. Not thread-safe: call from one thread. */
    fun ensure(context: Context, model: WhisperModel, cancelled: AtomicBoolean, onProgress: (Int) -> Unit = {}): File {
        val file = file(context, model)
        if (file.isFile) return file
        file.parentFile!!.mkdirs()
        val partial = File(file.path + ".part")

        if (model.isBundled) {
            // Shipped in the APK: copy it out (whisper.cpp needs a real file). No network needed.
            context.assets.open(model.fileName).use { input -> FileOutputStream(partial).use { input.copyTo(it) } }
        } else {
            download(model, partial, cancelled, onProgress)
        }
        if (sha256(partial) != model.sha256) {
            partial.delete()
            throw IOException("Downloaded model is corrupt")
        }
        if (!partial.renameTo(file)) throw IOException("Could not install the model")
        // Keep only the model in use (and nothing half-downloaded of another one). A bundled
        // model deleted here is simply copied out of the APK again when it's next used.
        file.parentFile!!.listFiles()?.filter { it != file }?.forEach { it.delete() }
        Log.i(TAG, "Installed ${model.fileName}: ${file.length()} bytes")
        return file
    }

    /** Downloads into [partial], continuing an earlier interrupted download when possible. */
    private fun download(model: WhisperModel, partial: File, cancelled: AtomicBoolean, onProgress: (Int) -> Unit) {
        val existing = if (partial.isFile) partial.length() else 0L
        if (existing == model.sizeBytes) return

        val connection = URL(model.url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            if (existing > 0) connection.setRequestProperty("Range", "bytes=$existing-")
            val code = connection.responseCode
            val append = code == HttpURLConnection.HTTP_PARTIAL
            if (code != HttpURLConnection.HTTP_OK && !append) throw IOException("Model download failed: HTTP $code")
            Log.i(TAG, if (append) "Resuming ${model.fileName} at $existing bytes" else "Downloading ${model.fileName}")

            var written = if (append) existing else 0L
            var percent = -1
            connection.inputStream.use { input ->
                FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        if (cancelled.get()) throw IOException("Cancelled")
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        written += count
                        val now = (written * 100 / model.sizeBytes).toInt().coerceAtMost(100)
                        if (now != percent) {
                            percent = now
                            onProgress(now)
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        if (partial.length() != model.sizeBytes) {
            if (partial.length() > model.sizeBytes) partial.delete()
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
