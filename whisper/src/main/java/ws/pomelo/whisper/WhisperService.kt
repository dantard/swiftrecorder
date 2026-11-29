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

    /** A transcription, or (audio == null) only a model download. */
    private class Job(val audio: Uri?, val model: WhisperModel, val language: String?, val callback: IWhisperCallback) {
        val cancelled = AtomicBoolean()
    }

    private val jobs = ConcurrentHashMap<Long, Job>()
    private val nextId = AtomicLong(1)
    // Only touched on the worker thread.
    private var modelHandle = 0L
    private var loadedModel: WhisperModel? = null

    private val worker = object : ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, LinkedBlockingQueue()) {
        override fun terminated() = releaseModel()
    }

    private val binder = object : IWhisperService.Stub() {
        override fun transcribe(audioUri: String, model: String, language: String?, callback: IWhisperCallback): Long {
            return submit(Job(Uri.parse(audioUri), WhisperModel.valueOf(model), language?.takeIf { it.isNotBlank() }, callback))
        }

        override fun download(model: String, callback: IWhisperCallback): Long =
            submit(Job(null, WhisperModel.valueOf(model), null, callback))

        override fun cancel(jobId: Long) {
            jobs.remove(jobId)?.cancelled?.set(true)
        }
    }

    private fun submit(job: Job): Long {
        val id = nextId.getAndIncrement()
        jobs[id] = job
        worker.execute { run(id, job) }
        return id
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
                ModelStore.ensure(this, job.model, job.cancelled) { percent ->
                    try { job.callback.onProgress(percent) } catch (_: RemoteException) {}
                }
            } catch (e: IOException) {
                throw WhisperException("Model download failed: ${e.message}", retryable = true, cause = e)
            }
            val audioUri = job.audio
            if (audioUri == null) {
                // Download-only job: the model just needs to be on the device.
                if (loadedModel != null && loadedModel != job.model) releaseModel() // its file is gone now
                throw Done("")
            }
            val audio = try {
                AudioDecoder.decode(this, audioUri, MAX_DURATION_MS, job.cancelled)
            } catch (e: AudioTooLongException) {
                throw WhisperException("Too long for on-device transcription (max ${MAX_DURATION_MS / 60_000} min)", false, e)
            } catch (e: IOException) {
                throw WhisperException("Cannot decode recording: ${e.message}", retryable = false, cause = e)
            }
            if (job.cancelled.get()) return

            if (loadedModel != job.model) {
                releaseModel()
                val start = SystemClock.elapsedRealtime()
                modelHandle = WhisperNative.loadModel(model.path)
                loadedModel = job.model
                Log.i(TAG, "${job.model.displayName} model loaded in ${SystemClock.elapsedRealtime() - start} ms")
            }
            val start = SystemClock.elapsedRealtime()
            val audioCtx = Tuning.audioCtx(audio.size)
            val text = try {
                String(
                    WhisperNative.transcribe(
                        modelHandle, audio.samples, audio.size, job.language, audioCtx, Tuning.THREADS, job.cancelled
                    ),
                    Charsets.UTF_8
                )
            } catch (e: IOException) {
                releaseModel() // state after a failed run is unknown; reload next time
                throw e
            }
            val t = WhisperNative.lastTimings(modelHandle)
            Log.i(TAG, "Transcribed %.1f s of audio in %d ms (encode %.0f, decode %.0f ms; model=%s, audio_ctx=%d, language=%s)".format(
                audio.size / AudioDecoder.SAMPLE_RATE.toFloat(), SystemClock.elapsedRealtime() - start,
                t[0], t[1] + t[2] + t[3], job.model.displayName, audioCtx, job.language ?: "auto"
            ))
            Result.success(text.trim())
        } catch (e: Done) {
            Result.success(e.text)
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

    /** Early, successful end of a job. */
    private class Done(val text: String) : Exception()

    private fun releaseModel() {
        if (modelHandle != 0L) {
            WhisperNative.releaseModel(modelHandle)
            modelHandle = 0L
            loadedModel = null
        }
    }

    companion object {
        private const val TAG = "WhisperService"
        /** whisper.cpp needs all the audio in memory: 30 min of 16 kHz floats is ~115 MB. */
        private const val MAX_DURATION_MS = 30L * 60 * 1000
    }
}
