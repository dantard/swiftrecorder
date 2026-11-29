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
 * Transcribes one recording in the background, then generates its title/summary.
 * Survives the recorder activity closing, waits for network, and retries transient failures.
 * With KEY_TITLE_ONLY it skips transcription and only (re)generates the title.
 */
class TranscriptionWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val uri = inputData.getString(KEY_URI)?.let(Uri::parse) ?: return Result.failure()
        val store = TranscriptStore(applicationContext)

        val text = if (inputData.getBoolean(KEY_TITLE_ONLY, false)) {
            (store.get(uri) as? TranscriptStore.Status.Done)?.text ?: return Result.success()
        } else {
            try {
                val language = inputData.getString(KEY_LANGUAGE)
                TranscriptionManager(applicationContext).transcribe(uri, language).also {
                    store.setDone(uri, it)
                    Log.d(TAG, "Transcribed $uri (${it.length} chars)")
                }
            } catch (e: TranscriptionException) {
                Log.e(TAG, "Transcription failed for $uri (attempt ${runAttemptCount + 1})", e)
                return if (e.retryable && runAttemptCount + 1 < MAX_ATTEMPTS) {
                    Result.retry()
                } else {
                    store.setFailed(uri, e.message ?: "Unknown error")
                    Result.failure()
                }
            }
        }

        generateTitle(store, uri, text)
        return Result.success()
    }

    /** Best effort: a failure here never fails the transcription; the card falls back to "Voice note". */
    private fun generateTitle(store: TranscriptStore, uri: Uri, text: String) {
        if (text.none { it.isLetterOrDigit() }) {
            store.setMeta(uri, TranscriptStore.Meta("", ""))
            return
        }
        val meta = try {
            SummaryManager().summarize(text)
        } catch (e: TranscriptionException) {
            Log.e(TAG, "Title generation failed for $uri", e)
            TranscriptStore.Meta("", "")
        }
        store.setMeta(uri, meta)
    }

    companion object {
        private const val TAG = "TranscriptionWorker"
        private const val KEY_URI = "uri"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_TITLE_ONLY = "title_only"
        private const val MAX_ATTEMPTS = 5

        private fun workName(uri: Uri) = "transcribe:$uri"

        private val networkConstraint =
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** [language] defaults to the language currently chosen on the recorder screen. */
        fun enqueue(
            context: Context,
            uri: Uri,
            language: TranscriptionLanguage = TranscriptionLanguage.get(context)
        ) {
            TranscriptStore(context).setPending(uri)

            val request = OneTimeWorkRequestBuilder<TranscriptionWorker>()
                .setInputData(workDataOf(KEY_URI to uri.toString(), KEY_LANGUAGE to language.code))
                .setConstraints(networkConstraint)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context)
                .enqueueUniqueWork(workName(uri), ExistingWorkPolicy.REPLACE, request)
        }

        /**
         * Generates a title for an already-transcribed recording (backfill for older notes).
         * Shares the transcription's work name with KEEP, so it never duplicates a running job.
         */
        fun enqueueTitle(context: Context, uri: Uri) {
            val request = OneTimeWorkRequestBuilder<TranscriptionWorker>()
                .setInputData(workDataOf(KEY_URI to uri.toString(), KEY_TITLE_ONLY to true))
                .setConstraints(networkConstraint)
                .build()

            WorkManager.getInstance(context)
                .enqueueUniqueWork(workName(uri), ExistingWorkPolicy.KEEP, request)
        }
    }
}
