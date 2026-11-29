package ws.pomelo.swiftrecorder

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Language hint sent to Whisper. code == null means auto-detect. */
enum class TranscriptionLanguage(val code: String?, val label: String, val short: String) {
    AUTO(null, "Auto-detect", "Auto"),
    ENGLISH("en", "English", "English"),
    SPANISH("es", "Español", "Español"),
    CATALAN("ca", "Català", "Català"),
    FRENCH("fr", "Français", "Français"),
    ITALIAN("it", "Italiano", "Italiano"),
    GERMAN("de", "Deutsch", "Deutsch"),
    PORTUGUESE("pt", "Português", "Português");

    companion object {
        private const val PREFS = "settings"
        private const val KEY = "transcription_language"

        fun get(context: Context): TranscriptionLanguage {
            val name = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            return entries.firstOrNull { it.name == name } ?: AUTO
        }

        fun set(context: Context, language: TranscriptionLanguage) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, language.name).apply()
        }

        /** Single-choice dialog; [onPick] receives the chosen language. */
        fun showPicker(context: Context, title: String, current: TranscriptionLanguage, onPick: (TranscriptionLanguage) -> Unit) {
            MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setSingleChoiceItems(entries.map { it.label }.toTypedArray(), current.ordinal) { dialog, which ->
                    dialog.dismiss()
                    onPick(entries[which])
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }
}
