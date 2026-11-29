package ws.pomelo.swiftrecorder

import android.content.Context
import ws.pomelo.whisper.WhisperModel

/** Which on-device Whisper model transcribes recordings. Chosen in SettingsActivity. */
enum class TranscriptionEngine(val label: String, val model: WhisperModel) {
    TINY("Tiny", WhisperModel.TINY),
    BASE("Base", WhisperModel.BASE),
    SMALL("Small", WhisperModel.SMALL);

    companion object {
        private const val PREFS = "settings"
        private const val KEY = "transcription_engine"

        /** Older values ("LOCAL", or the removed "CLOUD") map to the default. */
        fun fromName(name: String?): TranscriptionEngine? = entries.firstOrNull { it.name == name }

        fun get(context: Context): TranscriptionEngine =
            fromName(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)) ?: TINY

        fun set(context: Context, engine: TranscriptionEngine) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, engine.name).apply()
        }
    }
}
