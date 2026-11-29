package ws.pomelo.swiftrecorder

import android.content.ContentUris
import android.content.ContentValues
import android.content.SharedPreferences
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "ListRecordings"

class ListRecordingsActivity : AppCompatActivity() {

    private lateinit var recyclerView: RecyclerView
    private var mediaPlayer: MediaPlayer? = null
    private lateinit var adapter: RecordingsAdapter
    private lateinit var transcriptStore: TranscriptStore

    // Refresh when a background transcription finishes (fires on the main thread).
    private val transcriptListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        refreshList()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_list_recordings)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.list_main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        recyclerView = findViewById(R.id.recordingsRecyclerView)
        recyclerView.layoutManager = LinearLayoutManager(this)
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
        adapter = RecordingsAdapter(
            recordings.toMutableList(),
            onClick = { uri -> playRecording(uri) },
            onLongClick = { recording -> showOptionsDialog(recording) }
        )
        recyclerView.adapter = adapter
    }

    private fun loadRecordings(): List<Recording> {
        val recordings = mutableListOf<Recording>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATE_ADDED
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

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn)
                    val dateAdded = cursor.getLong(dateColumn)
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    recordings.add(Recording(name, contentUri, dateAdded, transcriptStore.get(contentUri)))
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error loading recordings", e)
        }
        return recordings
    }

    private fun showOptionsDialog(recording: Recording) {
        val options = arrayOf("Rename", "Delete", "Transcribe again")
        AlertDialog.Builder(this)
            .setTitle(recording.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showRenameDialog(recording)
                    1 -> showDeleteConfirmation(recording)
                    2 -> TranscriptionWorker.enqueue(applicationContext, recording.uri)
                }
            }
            .show()
    }

    private fun showRenameDialog(recording: Recording) {
        val input = EditText(this)
        input.setText(recording.name.substringBeforeLast("."))

        AlertDialog.Builder(this)
            .setTitle("Rename Recording")
            .setView(input)
            .setPositiveButton("Rename") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    renameRecording(recording, "$newName.m4a")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun renameRecording(recording: Recording, newFullName: String) {
        try {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, newFullName)
            }
            contentResolver.update(recording.uri, values, null, null)
            refreshList()
            Toast.makeText(this, "Renamed to $newFullName", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e(TAG, "Rename failed", e)
            Toast.makeText(this, "Rename failed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDeleteConfirmation(recording: Recording) {
        AlertDialog.Builder(this)
            .setTitle("Delete Recording")
            .setMessage("Are you sure you want to delete ${recording.name}?")
            .setPositiveButton("Delete") { _, _ ->
                deleteRecording(recording)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun deleteRecording(recording: Recording) {
        try {
            contentResolver.delete(recording.uri, null, null)
            transcriptStore.remove(recording.uri)
            refreshList()
            Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e(TAG, "Delete failed", e)
            Toast.makeText(this, "Delete failed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun playRecording(uri: Uri) {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setDataSource(this@ListRecordingsActivity, uri)
                setOnPreparedListener {
                    it.start()
                    Toast.makeText(this@ListRecordingsActivity, "Playing...", Toast.LENGTH_SHORT).show()
                }
                setOnErrorListener { mp, what, extra ->
                    Log.e(TAG, "MediaPlayer error: $what, $extra")
                    Toast.makeText(this@ListRecordingsActivity, "Error playing audio", Toast.LENGTH_SHORT).show()
                    true
                }
                prepareAsync()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to play recording", e)
            Toast.makeText(this, "Error playing audio", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onStop() {
        super.onStop()
        mediaPlayer?.release()
        mediaPlayer = null
    }

    class RecordingsAdapter(
        private val recordings: MutableList<Recording>,
        private val onClick: (Uri) -> Unit,
        private val onLongClick: (Recording) -> Unit
    ) : RecyclerView.Adapter<RecordingsAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.recordingName)
            val details: TextView = view.findViewById(R.id.recordingDetails)
            val transcript: TextView = view.findViewById(R.id.recordingTranscript)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_recording, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val recording = recordings[position]
            holder.name.text = recording.name
            val date = Date(recording.dateAdded * 1000L)
            val format = SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.getDefault())
            holder.details.text = format.format(date)

            val status = recording.transcript
            holder.transcript.visibility = if (status is TranscriptStore.Status.None) View.GONE else View.VISIBLE
            holder.transcript.alpha = if (status is TranscriptStore.Status.Done) 1f else 0.6f
            holder.transcript.text = when (status) {
                is TranscriptStore.Status.Done -> status.text.ifEmpty { "(no speech detected)" }
                is TranscriptStore.Status.Pending -> "Transcribing…"
                is TranscriptStore.Status.Failed -> "Transcription failed: ${status.reason}\nLong-press → Transcribe again"
                TranscriptStore.Status.None -> ""
            }

            holder.itemView.setOnClickListener { onClick(recording.uri) }
            holder.itemView.setOnLongClickListener {
                onLongClick(recording)
                true
            }
        }

        override fun getItemCount() = recordings.size
    }
}