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
 * Transcribes one recording in the background, then generates its title/summary.
 * Survives the recorder activity closing, waits for network, and retries transient failures.
 * With KEY_TITLE_ONLY it skips transcription and only (re)generates the title.
 *
 * With the LOCAL engine it runs without a network constraint and tries on-device Whisper first; if that
 * fails it falls back to Groq, and if Groq is unreachable it hands over to a cloud job that waits
 * for network.
 */
class TranscriptionWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val uri = inputData.getString(KEY_URI)?.let(Uri::parse) ?: return Result.failure()
        val store = TranscriptStore(applicationContext)

        val text = if (inputData.getBoolean(KEY_TITLE_ONLY, false)) {
            (store.get(uri) as? TranscriptStore.Status.Done)?.text ?: return Result.success()
        } else {
            try {
                transcribe(uri).also {
                    store.setDone(uri, it)
                    Log.d(TAG, "Transcribed $uri (${it.length} chars)")
                }
            } catch (_: DeferredToCloud) {
                return Result.success() // the follow-up cloud job takes over; still Pending
            } catch (e: TranscriptionException) {
                if (isStopped) {
                    // The system stopped the job (e.g. Samsung pauses background jobs on every app
                    // switch). WorkManager reschedules it and ignores our result: not a failure.
                    Log.i(TAG, "Stopped while transcribing $uri (stop reason $stopReason), will rerun")
                    if (stopReason == WorkInfo.STOP_REASON_TIMEOUT) markLocalTimedOut(uri)
                    return Result.retry()
                }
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

    private val timeouts get() = applicationContext.getSharedPreferences("whisper_timeouts", Context.MODE_PRIVATE)

    private fun markLocalTimedOut(uri: Uri) = timeouts.edit().putBoolean(uri.toString(), true).apply()

    private fun localTimedOut(uri: Uri) = timeouts.getBoolean(uri.toString(), false)

    /** Signals that a cloud job was queued to finish this transcription once online. */
    private object DeferredToCloud : Exception()

    private fun transcribe(uri: Uri): String {
        val language = inputData.getString(KEY_LANGUAGE)
        val cloud = TranscriptionManager(applicationContext)
        val engine = inputData.getString(KEY_ENGINE)
            ?.let { name -> TranscriptionEngine.entries.firstOrNull { it.name == name } }
            ?: TranscriptionEngine.CLOUD
        if (engine == TranscriptionEngine.CLOUD) return cloud.transcribe(uri, language)

        // On-device runs can be stopped by the system and rerun; give up on them (and use the cloud) only
        // after a real timeout (too slow for the ~10-minute job limit) or too many reruns.
        val giveUpLocal = localTimedOut(uri) || runAttemptCount >= MAX_LOCAL_RUNS
        if (!giveUpLocal || !cloud.isConfigured) {
            try {
                return Whisper.transcribe(applicationContext, uri, language, isCancelled = ::isStopped)
                    .also { Log.d(TAG, "Transcribed $uri on-device") }
            } catch (e: WhisperException) {
                if (!cloud.isConfigured || isStopped) throw TranscriptionException(e.message ?: "On-device error", e.retryable, e)
                Log.w(TAG, "On-device transcription failed, falling back to Groq: ${e.message}")
            }
        }

        try {
            return cloud.transcribe(uri, language)
        } catch (e: TranscriptionException) {
            if (!e.retryable) throw e
            // Probably offline: this job has no network constraint, so let a cloud job wait for it.
            Log.w(TAG, "Groq fallback unavailable, deferring $uri until online: ${e.message}")
            enqueueWork(applicationContext, uri, language, TranscriptionEngine.CLOUD, ExistingWorkPolicy.APPEND_OR_REPLACE)
            throw DeferredToCloud
        }
    }

    /**
     * Best effort: a failure here never fails the transcription; the card falls back to "Voice note".
     * A transient failure (e.g. offline after an on-device transcription) leaves the title unset,
     * so the list screen's backfill retries it once there is network.
     */
    private fun generateTitle(store: TranscriptStore, uri: Uri, text: String) {
        if (text.none { it.isLetterOrDigit() }) {
            store.setMeta(uri, TranscriptStore.Meta("", ""))
            return
        }
        val meta = try {
            SummaryManager().summarize(text)
        } catch (e: TranscriptionException) {
            Log.e(TAG, "Title generation failed for $uri", e)
            if (e.retryable) return
            TranscriptStore.Meta("", "")
        }
        store.setMeta(uri, meta)
    }

    companion object {
        private const val TAG = "TranscriptionWorker"
        private const val KEY_URI = "uri"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_TITLE_ONLY = "title_only"
        private const val KEY_ENGINE = "engine"
        private const val MAX_ATTEMPTS = 5
        private const val MAX_LOCAL_RUNS = 5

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
            enqueueWork(context, uri, language.code, TranscriptionEngine.get(context), ExistingWorkPolicy.REPLACE)
        }

        private fun enqueueWork(
            context: Context,
            uri: Uri,
            languageCode: String?,
            engine: TranscriptionEngine,
            policy: ExistingWorkPolicy
        ) {
            val request = OneTimeWorkRequestBuilder<TranscriptionWorker>()
                .setInputData(
                    workDataOf(KEY_URI to uri.toString(), KEY_LANGUAGE to languageCode, KEY_ENGINE to engine.name)
                )
                // On-device transcription doesn't need network; it defers to a cloud job if the fallback does.
                .setConstraints(if (engine == TranscriptionEngine.LOCAL) Constraints.NONE else networkConstraint)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(workName(uri), policy, request)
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
