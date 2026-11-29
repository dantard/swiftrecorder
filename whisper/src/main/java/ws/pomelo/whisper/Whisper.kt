package ws.pomelo.whisper

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.RemoteException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A failed on-device transcription. [retryable] = worth trying again later (e.g. model download failed). */
class WhisperException(message: String, val retryable: Boolean, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * On-device transcription with whisper.cpp: the only public API of this module.
 *
 * Self-contained: the first call with a model downloads it into app storage, and the work runs
 * in a private ":whisper" process so a crash or out-of-memory there can't take the app down.
 */
object Whisper {

    /** whisper.cpp is built for x86_64 and for 64-bit ARM with dot-product + FP16 (ARMv8.2, 2017 on). */
    fun isDeviceSupported(): Boolean = when (Build.SUPPORTED_ABIS.firstOrNull()) {
        "arm64-v8a" -> armFeatures.containsAll(listOf("asimddp", "asimdhp"))
        "x86_64" -> true
        else -> false
    }

    private val armFeatures: Set<String> by lazy {
        try {
            java.io.File("/proc/cpuinfo").readLines()
                .firstOrNull { it.startsWith("Features") }
                ?.substringAfter(':')?.trim()?.split(Regex("\\s+"))?.toSet() ?: emptySet()
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun isModelDownloaded(context: Context, model: WhisperModel): Boolean = ModelStore.file(context, model).isFile

    /**
     * Blocking: call from a background thread, never the main thread. Returns the transcript
     * (empty if there was no speech). [audio] is any audio Android can decode, up to 30 minutes.
     * [language] is an ISO-639-1 code ("es", "en"…) or null to auto-detect (about 2x slower).
     * [model] is downloaded on first use (see [WhisperModel] for sizes).
     * [isCancelled] is polled about once a second; returning true cancels the job.
     */
    fun transcribe(
        context: Context,
        audio: Uri,
        language: String?,
        model: WhisperModel = WhisperModel.TINY,
        isCancelled: () -> Boolean = { false },
    ): String {
        if (!isDeviceSupported()) throw WhisperException("On-device transcription needs a 64-bit device", retryable = false)

        val events = LinkedBlockingQueue<Any>() // IWhisperService, String (text) or WhisperException
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                events.offer(IWhisperService.Stub.asInterface(binder))
            }

            override fun onServiceDisconnected(name: ComponentName) {
                events.offer(WhisperException("Transcription process stopped (out of memory?)", retryable = true))
            }
        }
        val callback = object : IWhisperCallback.Stub() {
            override fun onSuccess(transcript: String) {
                events.offer(transcript)
            }

            override fun onFailure(message: String?, retryable: Boolean) {
                events.offer(WhisperException(message ?: "Unknown error", retryable))
            }
        }

        val app = context.applicationContext
        if (!app.bindService(Intent(app, WhisperService::class.java), connection, Context.BIND_AUTO_CREATE)) {
            app.unbindService(connection)
            throw WhisperException("Cannot start the transcription service", retryable = false)
        }
        var service: IWhisperService? = null
        var jobId = -1L
        try {
            service = when (val connected = next(events, isCancelled)) {
                is IWhisperService -> connected
                is WhisperException -> throw connected
                else -> throw WhisperException("Cancelled", retryable = false)
            }
            jobId = try {
                service.transcribe(audio.toString(), model.name, language, callback)
            } catch (e: RemoteException) {
                throw WhisperException("Transcription process stopped", retryable = true, cause = e)
            }
            return when (val result = next(events, isCancelled)) {
                is String -> result.also { jobId = -1 }
                is WhisperException -> throw result.also { jobId = -1 }
                else -> throw WhisperException("Cancelled", retryable = false)
            }
        } finally {
            if (jobId >= 0) try { service?.cancel(jobId) } catch (_: RemoteException) {}
            app.unbindService(connection)
        }
    }

    /** Next event, or null once [isCancelled] turns true. */
    private fun next(events: LinkedBlockingQueue<Any>, isCancelled: () -> Boolean): Any? {
        while (!isCancelled()) {
            try {
                events.poll(1, TimeUnit.SECONDS)?.let { return it }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }
        return null
    }
}
