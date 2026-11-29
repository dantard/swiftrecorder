package ws.pomelo.swiftrecorder

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.SharedPreferences
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.format.DateUtils
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.getSystemService
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "ListRecordings"

/** Names produced by MainActivity, e.g. Recording_20261129_131500.m4a */
private val DEFAULT_NAME = Regex("""Recording_\d{8}_\d{6}\.m4a""")

class ListRecordingsActivity : AppCompatActivity() {

    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: View
    private lateinit var subtitle: TextView
    private lateinit var transcriptStore: TranscriptStore
    private val adapter = RecordingsAdapter(
        onPlayClick = { togglePlayback(it) },
        onLongClick = { showOptionsDialog(it) }
    )
    private var mediaPlayer: MediaPlayer? = null

    // Refresh when a background transcription finishes (fires on the main thread).
    private val transcriptListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        refreshList()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_list_recordings)

        recyclerView = findViewById(R.id.recordingsRecyclerView)
        emptyView = findViewById(R.id.emptyView)
        subtitle = findViewById(R.id.subtitleTextView)

        // Top inset on the whole screen; bottom inset as list padding so cards scroll under the nav bar.
        val listBottomPadding = recyclerView.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.list_main)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, 0)
            recyclerView.setPadding(0, recyclerView.paddingTop, 0, listBottomPadding + bars.bottom)
            insets
        }

        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter
        recyclerView.itemAnimator = null // avoid flicker on live transcript updates
        transcriptStore = TranscriptStore(this)
    }

    override fun onResume() {
        super.onResume()
        transcriptStore.registerListener(transcriptListener)
        refreshList()
    }

    override fun onPause() {
        super.onPause()
        transcriptStore.unregisterListener(transcriptListener)
    }

    private fun refreshList() {
        val recordings = loadRecordings()
        adapter.submit(recordings)
        emptyView.visibility = if (recordings.isEmpty()) View.VISIBLE else View.GONE
        subtitle.text = when (recordings.size) {
            0 -> "Nothing here yet"
            1 -> "1 recording"
            else -> "${recordings.size} recordings"
        }
    }

    private fun loadRecordings(): List<Recording> {
        val recordings = mutableListOf<Recording>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DURATION
        )

        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
        } else {
            "${MediaStore.Audio.Media.DATA} LIKE ?"
        }
        val selectionArgs = arrayOf("%${Environment.DIRECTORY_MUSIC}/SwiftRecorder%")

        try {
            contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val dateColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)

                while (cursor.moveToNext()) {
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        cursor.getLong(idColumn)
                    )
                    recordings.add(
                        Recording(
                            name = cursor.getString(nameColumn),
                            uri = contentUri,
                            dateAdded = cursor.getLong(dateColumn),
                            durationMs = cursor.getLong(durationColumn),
                            transcript = transcriptStore.get(contentUri)
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error loading recordings", e)
        }
        return recordings
    }

    private fun showOptionsDialog(recording: Recording) {
        val transcript = (recording.transcript as? TranscriptStore.Status.Done)?.text
        val actions = buildList {
            if (transcript?.any { it.isLetterOrDigit() } == true) add("Copy transcript" to { copyToClipboard(transcript) })
            add("Rename" to { showRenameDialog(recording) })
            add("Transcribe again…" to {
                TranscriptionLanguage.showPicker(
                    this@ListRecordingsActivity, "Spoken language", TranscriptionLanguage.get(this@ListRecordingsActivity)
                ) { TranscriptionWorker.enqueue(applicationContext, recording.uri, it) }
            })
            add("Delete" to { showDeleteConfirmation(recording) })
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(displayName(recording))
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }

    private fun copyToClipboard(text: String) {
        getSystemService<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("Transcript", text))
        // Android 13+ shows its own confirmation.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, "Transcript copied", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showRenameDialog(recording: Recording) {
        val input = TextInputEditText(this).apply {
            setText(recording.name.substringBeforeLast("."))
            setSingleLine()
            selectAll()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val field = TextInputLayout(this).apply { hint = "Name"; addView(input) }
        val container = FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(field) }

        MaterialAlertDialogBuilder(this)
            .setTitle("Rename recording")
            .setView(container)
            .setPositiveButton("Rename") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) renameRecording(recording, "$newName.m4a")
            }
            .setNegativeButton("Cancel", null)
            .show()
        input.requestFocus()
    }

    private fun renameRecording(recording: Recording, newFullName: String) {
        try {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, newFullName)
            }
            contentResolver.update(recording.uri, values, null, null)
            refreshList()
        } catch (e: Exception) {
            Log.e(TAG, "Rename failed", e)
            Toast.makeText(this, "Rename failed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDeleteConfirmation(recording: Recording) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete recording?")
            .setMessage("\"${displayName(recording)}\" and its transcript will be permanently deleted.")
            .setPositiveButton("Delete") { _, _ -> deleteRecording(recording) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun deleteRecording(recording: Recording) {
        try {
            if (adapter.playingUri == recording.uri) stopPlayback()
            contentResolver.delete(recording.uri, null, null)
            transcriptStore.remove(recording.uri)
            refreshList()
        } catch (e: Exception) {
            Log.e(TAG, "Delete failed", e)
            Toast.makeText(this, "Delete failed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun togglePlayback(recording: Recording) {
        if (adapter.playingUri == recording.uri) {
            stopPlayback()
            return
        }
        stopPlayback()
        try {
            mediaPlayer = MediaPlayer().apply {
                setDataSource(this@ListRecordingsActivity, recording.uri)
                setOnPreparedListener { it.start() }
                setOnCompletionListener { stopPlayback() }
                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "MediaPlayer error: $what, $extra")
                    Toast.makeText(this@ListRecordingsActivity, "Error playing audio", Toast.LENGTH_SHORT).show()
                    stopPlayback()
                    true
                }
                prepareAsync()
            }
            adapter.setPlaying(recording.uri)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to play recording", e)
            Toast.makeText(this, "Error playing audio", Toast.LENGTH_SHORT).show()
            stopPlayback()
        }
    }

    private fun stopPlayback() {
        mediaPlayer?.release()
        mediaPlayer = null
        adapter.setPlaying(null)
    }

    override fun onStop() {
        super.onStop()
        stopPlayback()
    }

    class RecordingsAdapter(
        private val onPlayClick: (Recording) -> Unit,
        private val onLongClick: (Recording) -> Unit
    ) : RecyclerView.Adapter<RecordingsAdapter.ViewHolder>() {

        private var recordings: List<Recording> = emptyList()
        private val expanded = mutableSetOf<Uri>()
        var playingUri: Uri? = null
            private set

        @SuppressLint("NotifyDataSetChanged")
        fun submit(list: List<Recording>) {
            recordings = list
            notifyDataSetChanged()
        }

        fun setPlaying(uri: Uri?) {
            val old = playingUri
            playingUri = uri
            recordings.indexOfFirst { it.uri == old }.takeIf { it >= 0 }?.let(::notifyItemChanged)
            recordings.indexOfFirst { it.uri == uri }.takeIf { it >= 0 }?.let(::notifyItemChanged)
        }

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.recordingName)
            val details: TextView = view.findViewById(R.id.recordingDetails)
            val playButton: View = view.findViewById(R.id.playButton)
            val playIcon: ImageView = view.findViewById(R.id.playIcon)
            val transcriptContainer: View = view.findViewById(R.id.transcriptContainer)
            val transcriptProgress: CircularProgressIndicator = view.findViewById(R.id.transcriptProgress)
            val transcript: TextView = view.findViewById(R.id.recordingTranscript)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_recording, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val recording = recordings[position]
            holder.name.text = displayName(recording)
            holder.details.text = buildString {
                append(formatDate(recording.dateAdded * 1000L))
                if (recording.durationMs > 0) append("  ·  ").append(formatDuration(recording.durationMs))
            }

            val playing = recording.uri == playingUri
            holder.playIcon.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            holder.playIcon.contentDescription = if (playing) "Stop" else "Play"

            // Transcript block
            val status = recording.transcript
            holder.transcriptContainer.visibility =
                if (status is TranscriptStore.Status.None) View.GONE else View.VISIBLE
            holder.transcriptProgress.visibility =
                if (status is TranscriptStore.Status.Pending) View.VISIBLE else View.GONE
            val muted = MaterialColors.getColor(holder.transcript, MaterialR.attr.colorOnSurfaceVariant)
            val normal = MaterialColors.getColor(holder.transcript, MaterialR.attr.colorOnSurface)
            val error = MaterialColors.getColor(holder.transcript, androidx.appcompat.R.attr.colorError)
            when (status) {
                is TranscriptStore.Status.Done -> {
                    // Whisper often returns just "." or similar for silence.
                    val hasSpeech = status.text.any { it.isLetterOrDigit() }
                    holder.transcript.text = if (hasSpeech) status.text else "No speech detected"
                    holder.transcript.setTextColor(if (hasSpeech) normal else muted)
                }
                is TranscriptStore.Status.Pending -> {
                    holder.transcript.text = "Transcribing…"
                    holder.transcript.setTextColor(muted)
                }
                is TranscriptStore.Status.Failed -> {
                    holder.transcript.text = "Transcription failed. Long-press to retry.\n${status.reason}"
                    holder.transcript.setTextColor(error)
                }
                TranscriptStore.Status.None -> holder.transcript.text = ""
            }
            holder.transcript.maxLines = if (recording.uri in expanded) Int.MAX_VALUE else 4

            holder.itemView.setOnClickListener { onPlayClick(recording) }
            holder.playButton.setOnClickListener { onPlayClick(recording) }
            holder.transcriptContainer.setOnClickListener {
                if (!expanded.add(recording.uri)) expanded.remove(recording.uri)
                notifyItemChanged(holder.bindingAdapterPosition)
            }
            val longClick = View.OnLongClickListener { onLongClick(recording); true }
            holder.itemView.setOnLongClickListener(longClick)
            holder.transcriptContainer.setOnLongClickListener(longClick)
        }

        override fun getItemCount() = recordings.size
    }
}

private fun displayName(recording: Recording): String =
    if (DEFAULT_NAME.matches(recording.name)) "Voice note"
    else recording.name.substringBeforeLast(".")

private fun formatDate(millis: Long): String {
    val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
    return when {
        DateUtils.isToday(millis) -> "Today, $time"
        DateUtils.isToday(millis + DateUtils.DAY_IN_MILLIS) -> "Yesterday, $time"
        else -> SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(millis))
    }
}

private fun formatDuration(ms: Long): String {
    val total = ms / 1000
    return if (total >= 3600) {
        String.format(Locale.US, "%d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60)
    } else {
        String.format(Locale.US, "%d:%02d", total / 60, total % 60)
    }
}
