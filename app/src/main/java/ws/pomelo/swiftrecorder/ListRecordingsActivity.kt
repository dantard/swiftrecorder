package ws.pomelo.swiftrecorder

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Environment
import android.provider.MediaStore
import android.text.SpannableString
import android.text.Spanned
import android.text.format.DateUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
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
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.text.Normalizer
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
    private lateinit var searchLayout: View
    private lateinit var searchInput: TextView
    private lateinit var noResultsView: TextView
    private var allRecordings: List<Recording> = emptyList()
    private lateinit var transcriptStore: TranscriptStore
    private val adapter = RecordingsAdapter(
        onPlayClick = { togglePlayback(it) },
        onLongClick = { showOptionsDialog(it) },
        onShareClick = { shareTranscript(it) },
        playbackState = { playbackState() }
    )
    private var mediaPlayer: MediaPlayer? = null
    private var playerPrepared = false
    private val uiHandler = Handler(Looper.getMainLooper())

    // Moves the playing card's progress bar ~5x per second, without rebinding the whole item.
    private val progressTicker = object : Runnable {
        override fun run() {
            val uri = adapter.playingUri ?: return
            val position = adapter.positionOf(uri)
            (recyclerView.findViewHolderForAdapterPosition(position) as? RecordingsAdapter.ViewHolder)
                ?.let { adapter.bindProgress(it, animate = true) }
            uiHandler.postDelayed(this, 200)
        }
    }

    /** Current playback position and duration in ms, or null before the player is ready. */
    private fun playbackState(): Pair<Int, Int>? {
        val mp = mediaPlayer ?: return null
        if (!playerPrepared) return null
        return try {
            mp.currentPosition to mp.duration
        } catch (_: IllegalStateException) {
            null
        }
    }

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
        searchLayout = findViewById(R.id.searchLayout)
        searchInput = findViewById(R.id.searchInput)
        noResultsView = findViewById(R.id.noResultsView)

        searchInput.doAfterTextChanged {
            applyFilter()
            recyclerView.scrollToPosition(0)
        }
        searchInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus()
                true
            } else false
        }

        findViewById<View>(R.id.settingsButton).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        val recordFab = findViewById<ExtendedFloatingActionButton>(R.id.recordFab)
        recordFab.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
        }
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 8 && recordFab.isExtended) recordFab.shrink()
                else if (dy < -8 && !recordFab.isExtended) recordFab.extend()
            }
        })

        // Top inset on the whole screen; bottom inset as list padding so cards scroll under the
        // nav bar, and as FAB margin so the button sits above it.
        val listBottomPadding = recyclerView.paddingBottom
        val fabMargin = (recordFab.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.list_main)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, 0)
            recyclerView.setPadding(0, recyclerView.paddingTop, 0, listBottomPadding + bars.bottom)
            (recordFab.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = fabMargin + bars.bottom
            recordFab.requestLayout()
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
        allRecordings = loadRecordings()
        // "No transcription" in Settings hides the transcript boxes (transcripts are kept).
        adapter.showTranscripts = TranscriptionEngine.get(this) != TranscriptionEngine.NONE
        applyFilter()
    }

    private fun applyFilter() {
        val query = searchInput.text.toString().trim()
        val terms = searchTerms(query)
        val shown = if (terms.isEmpty()) allRecordings else allRecordings.filter { matches(it, terms) }
        adapter.submit(shown, terms)

        val total = allRecordings.size
        emptyView.visibility = if (total == 0) View.VISIBLE else View.GONE
        searchLayout.visibility = if (total == 0) View.GONE else View.VISIBLE
        noResultsView.visibility = if (total > 0 && shown.isEmpty()) View.VISIBLE else View.GONE
        noResultsView.text = "No notes match “$query”"
        subtitle.text = when {
            total == 0 -> "Nothing here yet"
            terms.isNotEmpty() -> "${shown.size} of $total recordings"
            total == 1 -> "1 recording"
            else -> "$total recordings"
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
            if (TranscriptionEngine.get(this@ListRecordingsActivity) != TranscriptionEngine.NONE) add("Transcribe again…" to {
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

    /** Opens the system share sheet (WhatsApp chats appear there as direct-share targets). */
    private fun shareTranscript(text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, null))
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
                setOnPreparedListener {
                    playerPrepared = true
                    it.start()
                    uiHandler.removeCallbacks(progressTicker)
                    uiHandler.post(progressTicker)
                }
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
        uiHandler.removeCallbacks(progressTicker)
        mediaPlayer?.release()
        mediaPlayer = null
        playerPrepared = false
        adapter.setPlaying(null)
    }

    override fun onStop() {
        super.onStop()
        stopPlayback()
    }

    class RecordingsAdapter(
        private val onPlayClick: (Recording) -> Unit,
        private val onLongClick: (Recording) -> Unit,
        private val onShareClick: (String) -> Unit,
        private val playbackState: () -> Pair<Int, Int>?
    ) : RecyclerView.Adapter<RecordingsAdapter.ViewHolder>() {

        private var recordings: List<Recording> = emptyList()
        private var terms: List<String> = emptyList()
        private val expanded = mutableSetOf<Uri>()
        var playingUri: Uri? = null
            private set

        @SuppressLint("NotifyDataSetChanged")
        var showTranscripts = true

        fun submit(list: List<Recording>, searchTerms: List<String> = emptyList()) {
            recordings = list
            terms = searchTerms
            notifyDataSetChanged()
        }

        fun positionOf(uri: Uri): Int = recordings.indexOfFirst { it.uri == uri }

        /** Updates the progress bar and "0:02 / 0:06" label of the playing card. */
        fun bindProgress(holder: ViewHolder, animate: Boolean) {
            val (position, duration) = playbackState() ?: (0 to 0)
            val fraction = if (duration > 0) position * 1000 / duration else 0
            holder.playbackProgress.setProgressCompat(fraction, animate)
            holder.playbackTime.text =
                "${formatDuration(position.toLong())} / ${formatDuration(duration.toLong())}"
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
            val shareButton: View = view.findViewById(R.id.shareButton)
            val transcriptContainer: View = view.findViewById(R.id.transcriptContainer)
            val transcriptProgress: CircularProgressIndicator = view.findViewById(R.id.transcriptProgress)
            val transcript: TextView = view.findViewById(R.id.recordingTranscript)
            val playbackRow: View = view.findViewById(R.id.playbackRow)
            val playbackProgress: LinearProgressIndicator = view.findViewById(R.id.playbackProgress)
            val playbackTime: TextView = view.findViewById(R.id.playbackTime)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_recording, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val recording = recordings[position]
            val hlBg = MaterialColors.getColor(holder.name, MaterialR.attr.colorPrimaryContainer)
            val hlFg = MaterialColors.getColor(holder.name, MaterialR.attr.colorOnPrimaryContainer)
            holder.name.text = highlight(displayName(recording), terms, hlBg, hlFg)
            // The date is already the title of auto-named notes; don't repeat it.
            holder.details.text = listOfNotNull(
                formatDate(recording.dateAdded * 1000L).takeUnless { isAutoNamed(recording) },
                recording.durationMs.takeIf { it > 0 }?.let(::formatDuration),
            ).joinToString("  ·  ")

            val playing = recording.uri == playingUri
            holder.playIcon.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            holder.playIcon.contentDescription = if (playing) "Stop" else "Play"
            holder.playbackRow.visibility = if (playing) View.VISIBLE else View.GONE
            if (playing) bindProgress(holder, animate = false)

            // Transcript block
            val status = recording.transcript
            holder.transcriptContainer.visibility =
                if (!showTranscripts || status is TranscriptStore.Status.None) View.GONE else View.VISIBLE
            holder.transcriptProgress.visibility =
                if (status is TranscriptStore.Status.Pending) View.VISIBLE else View.GONE
            val muted = MaterialColors.getColor(holder.transcript, MaterialR.attr.colorOnSurfaceVariant)
            val normal = MaterialColors.getColor(holder.transcript, MaterialR.attr.colorOnSurface)
            val error = MaterialColors.getColor(holder.transcript, androidx.appcompat.R.attr.colorError)
            val isExpanded = recording.uri in expanded
            when (status) {
                is TranscriptStore.Status.Done -> {
                    // Whisper often returns just "." or similar for silence.
                    val hasSpeech = status.text.any { it.isLetterOrDigit() }
                    if (!hasSpeech) {
                        holder.transcript.text = "No speech detected"
                        holder.transcript.setTextColor(muted)
                    } else {
                        // Collapsed, a search hit deep in the transcript is scrolled into view;
                        // tapping expands to the full transcript.
                        val transcriptHit = terms.isNotEmpty() && terms.any { it in fold(status.text) }
                        val body = if (transcriptHit && !isExpanded) snippet(status.text, terms) else status.text
                        holder.transcript.text = highlight(body, terms, hlBg, hlFg)
                        holder.transcript.setTextColor(normal)
                    }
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
            val shareText = (status as? TranscriptStore.Status.Done)?.text?.let(::asMessage)
                ?.takeIf { showTranscripts && it.any(Char::isLetterOrDigit) }
            holder.shareButton.visibility = if (shareText != null) View.VISIBLE else View.GONE
            holder.shareButton.setOnClickListener { shareText?.let(onShareClick) }

            holder.transcript.maxLines = if (isExpanded) Int.MAX_VALUE else 4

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

/** Custom names win; auto-named recordings are titled with their date and time. */
private fun displayName(recording: Recording): String =
    if (isAutoNamed(recording)) formatDate(recording.dateAdded * 1000L)
    else recording.name.substringBeforeLast(".")

private fun isAutoNamed(recording: Recording) = DEFAULT_NAME.matches(recording.name)

/**
 * Lowercases and strips accents one char at a time, so indices in the folded string match the
 * original (needed for highlighting). "Canción" -> "cancion", "niño" -> "nino".
 */
private fun fold(text: String): String {
    val sb = StringBuilder(text.length)
    for (c in text) sb.append(Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0].lowercaseChar())
    return sb.toString()
}

private fun searchTerms(query: String): List<String> =
    fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }

/** Every term must appear somewhere in the name or transcript. */
private fun matches(recording: Recording, terms: List<String>): Boolean {
    val haystack = fold(
        listOfNotNull(
            displayName(recording),
            (recording.transcript as? TranscriptStore.Status.Done)?.text
        ).joinToString("\n")
    )
    return terms.all { it in haystack }
}

/** Starts the text shortly before the first match so it is visible in the 4 collapsed lines. */
private fun snippet(text: String, terms: List<String>): String {
    val folded = fold(text)
    val first = terms.mapNotNull { t -> folded.indexOf(t).takeIf { it >= 0 } }.minOrNull() ?: return text
    if (first < 60) return text
    val cut = text.lastIndexOf(' ', first - 30).let { if (it < 0) first - 30 else it + 1 }
    return "…" + text.substring(cut)
}

private fun highlight(text: String, terms: List<String>, bg: Int, fg: Int): CharSequence {
    if (terms.isEmpty()) return text
    val folded = fold(text)
    val spannable = SpannableString(text)
    for (term in terms) {
        var i = folded.indexOf(term)
        while (i >= 0) {
            spannable.setSpan(BackgroundColorSpan(bg), i, i + term.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            spannable.setSpan(ForegroundColorSpan(fg), i, i + term.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = folded.indexOf(term, i + term.length)
        }
    }
    return spannable
}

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
