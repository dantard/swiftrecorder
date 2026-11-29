package ws.pomelo.swiftrecorder

import android.net.Uri

data class Recording(
    val name: String,
    val uri: Uri,
    val dateAdded: Long,
    val transcript: TranscriptStore.Status = TranscriptStore.Status.None
)
