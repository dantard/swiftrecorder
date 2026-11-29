package ws.pomelo.swiftrecorder

import android.content.Context
import android.net.Uri
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A failed online transcription. [retryable] = worth trying again later (network, rate limit). */
class CloudException(message: String, val retryable: Boolean, cause: Throwable? = null) : Exception(message, cause)

/** Transcribes with Groq or OpenAI, using the API key entered in Settings. */
class CloudTranscriber(private val context: Context, private val provider: CloudProvider) {

    /** Blocking: run off the main thread. [language] is an ISO-639-1 code, or null to auto-detect. */
    fun transcribe(audioUri: Uri, language: String?): String {
        val apiKey = provider.apiKey(context)
        if (apiKey.isBlank()) throw CloudException("No ${provider.displayName} API key: add it in Settings", retryable = false)

        val bytes = try {
            context.contentResolver.openInputStream(audioUri)?.use { it.readBytes() }
        } catch (e: Exception) {
            throw CloudException("Cannot read recording", retryable = false, cause = e)
        } ?: throw CloudException("Cannot read recording", retryable = false)
        if (bytes.size > MAX_UPLOAD_BYTES) {
            throw CloudException("Too large to upload (${bytes.size / 1_000_000} MB, max 25)", retryable = false)
        }

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "recording.m4a", bytes.toRequestBody("audio/mp4".toMediaType()))
            .addFormDataPart("model", provider.model)
            .addFormDataPart("response_format", "json")
            .apply { if (language != null) addFormDataPart("language", language) }
            .build()
        val request = Request.Builder()
            .url("${provider.baseUrl}/audio/transcriptions")
            .header("Authorization", "Bearer $apiKey")
            .post(body)
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                when {
                    response.isSuccessful -> return JSONObject(text).optString("text").trim()
                    response.code == 401 -> throw CloudException("${provider.displayName} rejected the API key", retryable = false)
                    // Rate limits and server errors are transient; other 4xx (bad file…) are not.
                    else -> throw CloudException(
                        "${provider.displayName}: HTTP ${response.code} ${errorMessage(text)}",
                        retryable = response.code == 429 || response.code >= 500
                    )
                }
            }
        } catch (e: IOException) {
            throw CloudException("Network error: ${e.message}", retryable = true, cause = e)
        } catch (e: JSONException) {
            throw CloudException("Unexpected response from ${provider.displayName}", retryable = false, cause = e)
        }
    }

    /** The "error.message" of an OpenAI-style error body, else the start of the body. */
    private fun errorMessage(body: String): String =
        try {
            JSONObject(body).getJSONObject("error").getString("message")
        } catch (_: JSONException) {
            body.take(200)
        }

    companion object {
        private const val MAX_UPLOAD_BYTES = 25L * 1024 * 1024 // both providers' limit

        private val httpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .build()
    }
}
