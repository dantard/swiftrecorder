package ws.pomelo.swiftrecorder

import android.content.Context
import ws.pomelo.whisper.WhisperModel

/**
 * What transcribes recordings: an on-device Whisper [model], an online [provider] (needs its
 * API key), or nothing ([NONE]: recordings are only saved). Chosen in SettingsActivity.
 */
enum class TranscriptionEngine(val label: String, val model: WhisperModel?, val provider: CloudProvider?) {
    TINY("Tiny", WhisperModel.TINY, null),
    BASE("Base", WhisperModel.BASE, null),
    SMALL("Small", WhisperModel.SMALL, null),
    GROQ("Groq · online", null, CloudProvider.GROQ),
    OPENAI("OpenAI Whisper · online", null, CloudProvider.OPENAI),
    NONE("No transcription", null, null);

    val isOnline get() = provider != null

    companion object {
        private const val PREFS = "settings"
        private const val KEY = "transcription_engine"

        /** Older values ("LOCAL", "CLOUD") map to the default. */
        fun fromName(name: String?): TranscriptionEngine? = entries.firstOrNull { it.name == name }

        fun get(context: Context): TranscriptionEngine =
            fromName(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)) ?: TINY

        fun set(context: Context, engine: TranscriptionEngine) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, engine.name).apply()
        }
    }
}
