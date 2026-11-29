package ws.pomelo.whisper

import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * The "server": runs in the private ":whisper" process (see the manifest). Jobs run one at a time:
 * download the model if needed -> decode the audio -> whisper.cpp. The model stays loaded while
 * any client is bound. Clients use [Whisper], never this class directly.
 */
internal class WhisperService : Service() {

    private class Job(val audio: Uri, val language: String?, val callback: IWhisperCallback) {
        val cancelled = AtomicBoolean()
    }

    private val jobs = ConcurrentHashMap<Long, Job>()
    private val nextId = AtomicLong(1)
    private var modelHandle = 0L // only touched on the worker thread

    private val worker = object : ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, LinkedBlockingQueue()) {
        override fun terminated() = releaseModel()
    }

    private val binder = object : IWhisperService.Stub() {
        override fun transcribe(audioUri: String, language: String?, callback: IWhisperCallback): Long {
            val id = nextId.getAndIncrement()
            val job = Job(Uri.parse(audioUri), language?.takeIf { it.isNotBlank() }, callback)
            jobs[id] = job
            worker.execute { run(id, job) }
            return id
        }

        override fun cancel(jobId: Long) {
            jobs.remove(jobId)?.cancelled?.set(true)
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        jobs.values.forEach { it.cancelled.set(true) }
        worker.shutdown()
        super.onDestroy()
    }

    private fun run(id: Long, job: Job) {
        val result = try {
            if (job.cancelled.get()) return
            val model = try {
                ModelStore.ensure(this, job.cancelled)
            } catch (e: IOException) {
                throw WhisperException("Model download failed: ${e.message}", retryable = true, cause = e)
            }
            val audio = try {
                AudioDecoder.decode(this, job.audio, MAX_DURATION_MS, job.cancelled)
            } catch (e: AudioTooLongException) {
                throw WhisperException("Too long for on-device transcription (max ${MAX_DURATION_MS / 60_000} min)", false, e)
            } catch (e: IOException) {
                throw WhisperException("Cannot decode recording: ${e.message}", retryable = false, cause = e)
            }
            if (job.cancelled.get()) return

            if (modelHandle == 0L) {
                val start = SystemClock.elapsedRealtime()
                modelHandle = WhisperNative.loadModel(model.path)
                Log.i(TAG, "Model loaded in ${SystemClock.elapsedRealtime() - start} ms")
            }
            val start = SystemClock.elapsedRealtime()
            val text = try {
                String(WhisperNative.transcribe(modelHandle, audio.samples, audio.size, job.language, job.cancelled), Charsets.UTF_8)
            } catch (e: IOException) {
                releaseModel() // state after a failed run is unknown; reload next time
                throw e
            }
            Log.i(TAG, "Transcribed ${audio.size / AudioDecoder.SAMPLE_RATE} s of audio in " +
                "${SystemClock.elapsedRealtime() - start} ms (language=${job.language ?: "auto"})")
            Result.success(text.trim())
        } catch (e: WhisperException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(WhisperException(e.message ?: e.javaClass.simpleName, retryable = false, cause = e))
        } catch (e: LinkageError) { // native library missing (unsupported ABI)
            Result.failure(WhisperException("whisper.cpp unavailable: ${e.message}", retryable = false, cause = e))
        }

        if (jobs.remove(id) == null) return // cancelled meanwhile
        try {
            result.fold(
                onSuccess = { job.callback.onSuccess(it) },
                onFailure = { job.callback.onFailure(it.message, (it as WhisperException).retryable) }
            )
        } catch (e: RemoteException) {
            Log.w(TAG, "Client gone before job $id finished", e)
        }
    }

    private fun releaseModel() {
        if (modelHandle != 0L) {
            WhisperNative.releaseModel(modelHandle)
            modelHandle = 0L
        }
    }

    companion object {
        private const val TAG = "WhisperService"
        /** whisper.cpp needs all the audio in memory: 30 min of 16 kHz floats is ~115 MB. */
        private const val MAX_DURATION_MS = 30L * 60 * 1000
    }
}
