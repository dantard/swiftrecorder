package ws.pomelo.swiftrecorder

import android.content.Context
import android.util.Log
import androidx.lifecycle.LiveData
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
import ws.pomelo.whisper.WhisperModel
import java.util.concurrent.TimeUnit

/** Downloads an on-device Whisper model as soon as it's chosen in Settings. Waits for network, resumes. */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val model = inputData.getString(KEY_MODEL)?.let { name -> WhisperModel.entries.firstOrNull { it.name == name } }
            ?: return Result.failure()
        return try {
            Whisper.download(applicationContext, model, ::isStopped) { setProgressAsync(workDataOf(KEY_PERCENT to it)) }
            Log.i(TAG, "${model.displayName} model ready")
            Result.success()
        } catch (e: WhisperException) {
            if (isStopped) return Result.retry() // stopped by the system: WorkManager reruns it
            Log.e(TAG, "Downloading the ${model.displayName} model failed (attempt ${runAttemptCount + 1})", e)
            if (e.retryable && runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val TAG = "ModelDownload"
        private const val NAME = "whisper-model-download"
        private const val KEY_MODEL = "model"
        const val KEY_PERCENT = "percent"
        private const val MAX_ATTEMPTS = 5

        /** Replaces any download in progress (only one model is kept on the device). */
        fun enqueue(context: Context, model: WhisperModel) {
            val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setInputData(workDataOf(KEY_MODEL to model.name))
                .addTag(tagFor(model))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }

        fun observe(context: Context): LiveData<List<WorkInfo>> =
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkLiveData(NAME)

        /** The model a download job is for (WorkInfo doesn't expose the input, so it's tagged). */
        fun modelOf(info: WorkInfo): WhisperModel? = WhisperModel.entries.firstOrNull { tagFor(it) in info.tags }

        private fun tagFor(model: WhisperModel) = "model:${model.name}"
    }
}
