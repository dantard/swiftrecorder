package ws.pomelo.swiftrecorder

import android.content.Context
import android.net.Uri
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Thrown when a transcription fails. [retryable] = worth trying again later. */
class TranscriptionException(message: String, val retryable: Boolean, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * Talks to an OpenAI-compatible `/audio/transcriptions` endpoint (Groq by default).
 * Switch provider by changing TRANSCRIPTION_BASE_URL / _MODEL / _API_KEY in local.properties,
 * e.g. https://api.openai.com/v1 with gpt-4o-mini-transcribe.
 */
class TranscriptionManager(private val context: Context) {

    private val apiKey = BuildConfig.TRANSCRIPTION_API_KEY
    private val baseUrl = BuildConfig.TRANSCRIPTION_BASE_URL.trimEnd('/')
    private val model = BuildConfig.TRANSCRIPTION_MODEL

    /** False when no API key was built in, so the cloud can't be used (not even as a fallback). */
    val isConfigured: Boolean get() = apiKey.isNotBlank()

    /**
     * Blocking call: run it off the main thread. Returns the text (possibly empty if no speech).
     * [language] is an ISO-639-1 code ("en", "es"…) or null to let Whisper auto-detect.
     */
    fun transcribe(audioUri: Uri, language: String? = null): String {
        if (apiKey.isBlank()) {
            throw TranscriptionException("API key not set (TRANSCRIPTION_API_KEY in local.properties)", retryable = false)
        }

        val bytes = try {
            context.contentResolver.openInputStream(audioUri)?.use { it.readBytes() }
        } catch (e: Exception) {
            throw TranscriptionException("Cannot read recording", retryable = false, cause = e)
        } ?: throw TranscriptionException("Cannot read recording", retryable = false)

        if (bytes.size > MAX_UPLOAD_BYTES) {
            throw TranscriptionException("Recording too large to transcribe (${bytes.size / 1_000_000} MB)", retryable = false)
        }

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "recording.m4a", bytes.toRequestBody("audio/mp4".toMediaType()))
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "verbose_json") // includes the detected language
            .apply { if (language != null) addFormDataPart("language", language) }
            .build()

        val request = Request.Builder()
            .url("$baseUrl/audio/transcriptions")
            .header("Authorization", "Bearer $apiKey")
            .post(body)
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    // 429 (rate limit) and 5xx are transient; other 4xx (bad key, bad file) are not.
                    val retryable = response.code == 429 || response.code >= 500
                    throw TranscriptionException("HTTP ${response.code}: ${text.take(300)}", retryable)
                }
                val json = JSONObject(text)
                Log.d(TAG, "Requested language=${language ?: "auto"}, detected=${json.optString("language")}")
                return json.optString("text").trim()
            }
        } catch (e: IOException) {
            throw TranscriptionException("Network error: ${e.message}", retryable = true, cause = e)
        }
    }

    companion object {
        private const val TAG = "Transcription"
        private const val MAX_UPLOAD_BYTES = 25L * 1024 * 1024
    }
}

/** Shared by all API calls (transcription + summaries). */
internal val httpClient: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(120, TimeUnit.SECONDS)
    .readTimeout(180, TimeUnit.SECONDS)
    .build()
