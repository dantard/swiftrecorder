package ws.pomelo.swiftrecorder

import android.net.Uri

data class Recording(
    val name: String,
    val uri: Uri,
    val dateAdded: Long,
    val durationMs: Long = 0,
    val transcript: TranscriptStore.Status = TranscriptStore.Status.None,
    val meta: TranscriptStore.Meta? = null
)
