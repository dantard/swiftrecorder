package ws.pomelo.swiftrecorder

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Generates a short title (and, for long notes, a summary) from a transcript using an
 * OpenAI-compatible chat endpoint — the same provider and key as transcription.
 */
class SummaryManager {

    private val apiKey = BuildConfig.TRANSCRIPTION_API_KEY
    private val baseUrl = BuildConfig.TRANSCRIPTION_BASE_URL.trimEnd('/')
    private val model = BuildConfig.SUMMARY_MODEL

    /** Blocking call: run it off the main thread. */
    fun summarize(transcript: String): TranscriptStore.Meta {
        if (apiKey.isBlank()) throw TranscriptionException("API key not set", retryable = false)

        val words = transcript.split(Regex("\\s+")).count { it.isNotBlank() }
        val wantSummary = words > SUMMARY_MIN_WORDS

        val system = buildString {
            append("You write a short title for a voice-note transcript. ")
            append("Reply with a JSON object {\"title\": string, \"summary\": string}. ")
            append("Rules for title: 2 to 6 words, in the same language as the note, no quotes, no trailing period. ")
            append("Use ONLY what the note actually says: never invent topics, names, tasks or details that are not in it. ")
            append("If the note states a clear action or topic, name it (e.g. \"Llamar al dentista el martes\"). ")
            append("If it has no clear topic (a test, small talk, a fragment), paraphrase its own words briefly. ")
            if (wantSummary) {
                append("summary: 1 to 3 short sentences with the key points, in the same language as the note, ")
                append("using only information present in the note.")
            } else {
                append("summary: always an empty string.")
            }
        }

        val payload = JSONObject()
            .put("model", model)
            .put("temperature", 0)
            .put("response_format", JSONObject().put("type", "json_object"))
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", transcript.take(MAX_INPUT_CHARS)))
            )
        // gpt-oss models reason before answering; this task needs very little.
        if (model.startsWith("openai/gpt-oss")) payload.put("reasoning_effort", "low")

        val request = Request.Builder()
            .url("$baseUrl/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val retryable = response.code == 429 || response.code >= 500
                    throw TranscriptionException("HTTP ${response.code}: ${body.take(300)}", retryable)
                }
                val content = JSONObject(body)
                    .getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").optString("content")
                val result = JSONObject(content)
                return TranscriptStore.Meta(
                    title = result.optString("title").trim().trimEnd('.').take(80),
                    summary = if (wantSummary) result.optString("summary").trim() else ""
                )
            }
        } catch (e: IOException) {
            throw TranscriptionException("Network error: ${e.message}", retryable = true, cause = e)
        } catch (e: org.json.JSONException) {
            throw TranscriptionException("Unexpected response: ${e.message}", retryable = false, cause = e)
        }
    }

    private companion object {
        const val SUMMARY_MIN_WORDS = 60
        const val MAX_INPUT_CHARS = 24_000
    }
}
