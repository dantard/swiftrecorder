package ws.pomelo.swiftrecorder

import android.content.Context
import ws.pomelo.whisper.WhisperModel

/**
 * Which model transcribes recordings: Groq in the cloud, or a Whisper model on the phone.
 * On-device options fall back to Groq when they can't do the job. Chosen in SettingsActivity.
 */
enum class TranscriptionEngine(val label: String, val whisperModel: WhisperModel?) {
    CLOUD("Groq (cloud)", null),
    TINY("On-device · Tiny", WhisperModel.TINY),
    BASE("On-device · Base", WhisperModel.BASE),
    SMALL("On-device · Small", WhisperModel.SMALL);

    val isLocal get() = whisperModel != null

    companion object {
        private const val PREFS = "settings"
        private const val KEY = "transcription_engine"

        /** Also reads "LOCAL", the name used before there was a choice of on-device models. */
        fun fromName(name: String?): TranscriptionEngine? =
            if (name == "LOCAL") TINY else entries.firstOrNull { it.name == name }

        fun get(context: Context): TranscriptionEngine =
            fromName(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)) ?: CLOUD

        fun set(context: Context, engine: TranscriptionEngine) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, engine.name).apply()
        }
    }
}
