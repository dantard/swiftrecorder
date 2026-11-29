package ws.pomelo.swiftrecorder

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Where recordings are transcribed. LOCAL falls back to the cloud when it can't do the job. */
enum class TranscriptionEngine(val label: String, val short: String) {
    CLOUD("Groq (cloud)", "Cloud"),
    LOCAL("On-device Whisper, Groq as fallback", "On-device");

    companion object {
        private const val PREFS = "settings"
        private const val KEY = "transcription_engine"

        fun get(context: Context): TranscriptionEngine {
            val name = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            return entries.firstOrNull { it.name == name } ?: CLOUD
        }

        fun set(context: Context, engine: TranscriptionEngine) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, engine.name).apply()
        }

        fun showPicker(context: Context, current: TranscriptionEngine, onPick: (TranscriptionEngine) -> Unit) {
            MaterialAlertDialogBuilder(context)
                .setTitle("Transcription")
                .setSingleChoiceItems(entries.map { it.label }.toTypedArray(), current.ordinal) { dialog, which ->
                    dialog.dismiss()
                    onPick(entries[which])
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }
}
