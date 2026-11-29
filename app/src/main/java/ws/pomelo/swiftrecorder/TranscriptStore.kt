package ws.pomelo.swiftrecorder

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONObject

/**
 * Persists transcripts and their status, keyed by recording URI.
 * Transcripts stay in the existing "transcripts" prefs file so earlier results are kept.
 */
class TranscriptStore(context: Context) {

    sealed class Status {
        data object None : Status()
        data object Pending : Status()
        data class Done(val text: String) : Status()
        data class Failed(val reason: String) : Status()
    }

    /** AI-generated title/summary. Empty strings = generation was attempted but produced nothing. */
    data class Meta(val title: String, val summary: String)

    private val transcripts = context.getSharedPreferences("transcripts", Context.MODE_PRIVATE)
    private val states = context.getSharedPreferences("transcript_status", Context.MODE_PRIVATE)
    private val metas = context.getSharedPreferences("transcript_meta", Context.MODE_PRIVATE)

    fun getMeta(uri: Uri): Meta? {
        val raw = metas.getString(uri.toString(), null) ?: return null
        return try {
            val json = JSONObject(raw)
            Meta(json.optString("title"), json.optString("summary"))
        } catch (_: Exception) {
            null
        }
    }

    fun setMeta(uri: Uri, meta: Meta) {
        val json = JSONObject().put("title", meta.title).put("summary", meta.summary)
        metas.edit().putString(uri.toString(), json.toString()).apply()
    }

    fun get(uri: Uri): Status {
        val key = uri.toString()
        transcripts.getString(key, null)?.let { return Status.Done(it) }
        val state = states.getString(key, null) ?: return Status.None
        return if (state == PENDING) Status.Pending else Status.Failed(state.removePrefix(FAILED))
    }

    fun setPending(uri: Uri) {
        transcripts.edit().remove(uri.toString()).apply()
        metas.edit().remove(uri.toString()).apply()
        states.edit().putString(uri.toString(), PENDING).apply()
    }

    fun setDone(uri: Uri, text: String) {
        transcripts.edit().putString(uri.toString(), text).apply()
        states.edit().remove(uri.toString()).apply()
    }

    fun setFailed(uri: Uri, reason: String) {
        states.edit().putString(uri.toString(), FAILED + reason).apply()
    }

    fun remove(uri: Uri) {
        transcripts.edit().remove(uri.toString()).apply()
        metas.edit().remove(uri.toString()).apply()
        states.edit().remove(uri.toString()).apply()
    }

    /** Listener fires on the main thread whenever any transcript or status changes. */
    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        transcripts.registerOnSharedPreferenceChangeListener(listener)
        states.registerOnSharedPreferenceChangeListener(listener)
        metas.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        transcripts.unregisterOnSharedPreferenceChangeListener(listener)
        states.unregisterOnSharedPreferenceChangeListener(listener)
        metas.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private companion object {
        const val PENDING = "pending"
        const val FAILED = "failed:"
    }
}
