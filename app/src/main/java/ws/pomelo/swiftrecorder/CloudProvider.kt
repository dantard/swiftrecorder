package ws.pomelo.swiftrecorder

import android.content.Context

/** Online transcription services (OpenAI-compatible /audio/transcriptions endpoints). */
enum class CloudProvider(val displayName: String, val baseUrl: String, val model: String, val keyHint: String) {
    GROQ("Groq", "https://api.groq.com/openai/v1", "whisper-large-v3", "gsk_…"),
    OPENAI("OpenAI", "https://api.openai.com/v1", "whisper-1", "sk-…");

    /** The user's API key for this provider, or "" if none. */
    fun apiKey(context: Context): String = prefs(context).getString(name, null).orEmpty()

    fun setApiKey(context: Context, key: String) {
        prefs(context).edit().putString(name, key.trim()).apply()
    }

    companion object {
        // Own file so backups can exclude it (see res/xml/*backup*_rules.xml).
        private fun prefs(context: Context) = context.getSharedPreferences("api_keys", Context.MODE_PRIVATE)
    }
}
