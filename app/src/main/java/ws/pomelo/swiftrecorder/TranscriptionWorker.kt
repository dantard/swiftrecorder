package ws.pomelo.swiftrecorder

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import ws.pomelo.whisper.Whisper
import ws.pomelo.whisper.WhisperException
import java.util.concurrent.TimeUnit

/**
 * Transcribes one recording in the background, on the device (Whisper) or online (Groq/OpenAI).
 * Survives the recorder activity closing and retries transient failures. Waits for network when
 * online, or when an on-device model still has to be downloaded.
 */
class TranscriptionWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val uri = inputData.getString(KEY_URI)?.let(Uri::parse) ?: return Result.failure()
        val store = TranscriptStore(applicationContext)
        val language = inputData.getString(KEY_LANGUAGE)
        val engine = TranscriptionEngine.fromName(inputData.getString(KEY_ENGINE)) ?: TranscriptionEngine.TINY

        if (engine == TranscriptionEngine.NONE) return Result.success() // turned off after it was queued

        engine.provider?.let { provider ->
            return try {
                val text = CloudTranscriber(applicationContext, provider).transcribe(uri, language)
                store.setDone(uri, text)
                Log.d(TAG, "Transcribed $uri with ${provider.displayName} (${text.length} chars)")
                Result.success()
            } catch (e: CloudException) {
                fail(store, uri, e, e.message, e.retryable)
            }
        }

        return try {
            val text = Whisper.transcribe(applicationContext, uri, language, engine.model!!, ::isStopped)
            store.setDone(uri, text)
            Log.d(TAG, "Transcribed $uri with ${engine.label} (${text.length} chars)")
            Result.success()
        } catch (e: WhisperException) {
            if (isStopped) {
                // The system stopped the job. WorkManager ignores our result and reruns it, except
                // after a timeout (~10 minutes): this model is too slow for the note, so give up.
                if (stopReason == WorkInfo.STOP_REASON_TIMEOUT) {
                    store.setFailed(uri, "Too slow for the ${engine.label} model: choose a smaller one in Settings")
                    WorkManager.getInstance(applicationContext).cancelUniqueWork(workName(uri))
                } else {
                    // E.g. Samsung pauses background jobs on every app switch: not a failure.
                    Log.i(TAG, "Stopped while transcribing $uri (stop reason $stopReason), will rerun")
                }
                return Result.retry()
            }
            fail(store, uri, e, e.message, e.retryable)
        }
    }

    private fun fail(store: TranscriptStore, uri: Uri, error: Exception, message: String?, retryable: Boolean): Result {
        Log.e(TAG, "Transcription failed for $uri (attempt ${runAttemptCount + 1})", error)
        return if (retryable && runAttemptCount + 1 < MAX_ATTEMPTS) {
            Result.retry()
        } else {
            store.setFailed(uri, message ?: "Unknown error")
            Result.failure()
        }
    }

    companion object {
        private const val TAG = "TranscriptionWorker"
        private const val KEY_URI = "uri"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_ENGINE = "engine"
        private const val MAX_ATTEMPTS = 5

        private fun workName(uri: Uri) = "transcribe:$uri"

        fun cancel(context: Context, uri: Uri) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(uri))
        }

        /** [language] defaults to the language chosen in Settings. Does nothing if transcription is off. */
        fun enqueue(
            context: Context,
            uri: Uri,
            language: TranscriptionLanguage = TranscriptionLanguage.get(context)
        ) {
            val engine = TranscriptionEngine.get(context)
            if (engine == TranscriptionEngine.NONE) return
            TranscriptStore(context).setPending(uri)
            // On-device needs network only to download the model on first use.
            val model = engine.model
            val constraints = if (model != null && Whisper.isModelDownloaded(context, model)) {
                Constraints.NONE
            } else {
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            }
            val request = OneTimeWorkRequestBuilder<TranscriptionWorker>()
                .setInputData(
                    workDataOf(KEY_URI to uri.toString(), KEY_LANGUAGE to language.code, KEY_ENGINE to engine.name)
                )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(workName(uri), ExistingWorkPolicy.REPLACE, request)
        }
    }
}
