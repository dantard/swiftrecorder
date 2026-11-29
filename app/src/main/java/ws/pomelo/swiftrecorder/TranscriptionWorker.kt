package ws.pomelo.swiftrecorder

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * Transcribes one recording in the background. Survives the recorder activity closing,
 * waits for network, and retries transient failures with backoff.
 */
class TranscriptionWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val uri = inputData.getString(KEY_URI)?.let(Uri::parse) ?: return Result.failure()
        val store = TranscriptStore(applicationContext)

        return try {
            val language = inputData.getString(KEY_LANGUAGE)
            val text = TranscriptionManager(applicationContext).transcribe(uri, language)
            store.setDone(uri, text)
            Log.d(TAG, "Transcribed $uri (${text.length} chars)")
            Result.success()
        } catch (e: TranscriptionException) {
            Log.e(TAG, "Transcription failed for $uri (attempt ${runAttemptCount + 1})", e)
            if (e.retryable && runAttemptCount + 1 < MAX_ATTEMPTS) {
                Result.retry()
            } else {
                store.setFailed(uri, e.message ?: "Unknown error")
                Result.failure()
            }
        }
    }

    companion object {
        private const val TAG = "TranscriptionWorker"
        private const val KEY_URI = "uri"
        private const val KEY_LANGUAGE = "language"
        private const val MAX_ATTEMPTS = 5

        /** [language] defaults to the language currently chosen on the recorder screen. */
        fun enqueue(
            context: Context,
            uri: Uri,
            language: TranscriptionLanguage = TranscriptionLanguage.get(context)
        ) {
            TranscriptStore(context).setPending(uri)

            val request = OneTimeWorkRequestBuilder<TranscriptionWorker>()
                .setInputData(workDataOf(KEY_URI to uri.toString(), KEY_LANGUAGE to language.code))
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context)
                .enqueueUniqueWork("transcribe:$uri", ExistingWorkPolicy.REPLACE, request)
        }
    }
}
