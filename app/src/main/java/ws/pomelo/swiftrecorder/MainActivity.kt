package ws.pomelo.swiftrecorder

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val LOG_TAG = "SwiftRecorder"
private const val REQUEST_RECORD_AUDIO_PERMISSION = 200

class MainActivity : AppCompatActivity() {

    private var recorder: MediaRecorder? = null
    private var currentRecordingUri: Uri? = null
    private var currentRecordingPfd: ParcelFileDescriptor? = null
    private var recordingStartTime: Long = 0L
    private lateinit var statusTextView: TextView
    private lateinit var transcriptionManager: TranscriptionManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        statusTextView = findViewById(R.id.statusTextView)
        transcriptionManager = TranscriptionManager(this)
        
        findViewById<Button>(R.id.finishButton).setOnClickListener {
            stopAndFinish()
        }

        if (!hasPermissions()) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_RECORD_AUDIO_PERMISSION
            )
        }
    }

    private fun stopAndFinish() {
        stopRecording()
        finishAndRemoveTask()
    }

    private fun hasPermissions(): Boolean {
        return ActivityCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_RECORD_AUDIO_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startRecording()
            } else {
                Toast.makeText(this, "Permission denied", Toast.LENGTH_SHORT).show()
                statusTextView.text = "Permission denied. Cannot record."
            }
        }
    }

    private fun createAudioUri(): Uri? {
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "Recording_$timeStamp.m4a"

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/SwiftRecorder")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
        }

        return contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
    }

    private fun startRecording() {
        if (!hasPermissions()) return
        if (recorder != null) return

        val uri = createAudioUri() ?: run {
            Log.e(LOG_TAG, "Failed to create MediaStore entry")
            return
        }
        currentRecordingUri = uri

        try {
            currentRecordingPfd = contentResolver.openFileDescriptor(uri, "w")
            val fd = currentRecordingPfd?.fileDescriptor ?: return

            recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(fd)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)  // add this line
                setAudioEncodingBitRate(128000)  // add this line
                setAudioChannels(1)

                prepare()
                start()
                recordingStartTime = System.currentTimeMillis()
                statusTextView.text = "Recording..."
                Log.d(LOG_TAG, "Recording started to URI: $uri")
            }
        } catch (e: Exception) {
            Log.e(LOG_TAG, "startRecording failed", e)
            statusTextView.text = "Recording failed to start"
            cleanupRecordingResources()
        }
    }

    private fun stopRecording() {
        if (recorder == null) return

        val duration = System.currentTimeMillis() - recordingStartTime
        recorder?.apply {
            try {
                stop()
                Log.d(LOG_TAG, "Recording stopped")
            } catch (e: Exception) {
                Log.e(LOG_TAG, "stop() failed", e)
            } finally {
                release()
            }
        }
        recorder = null

        currentRecordingUri?.let { uri ->
            if (duration < 3000) {
                contentResolver.delete(uri, null, null)
                Toast.makeText(this, "Recording discarded (too short)", Toast.LENGTH_SHORT).show()
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Audio.Media.IS_PENDING, 0)
                    }
                    contentResolver.update(uri, values, null, null)
                }
                Toast.makeText(this, "Recording saved", Toast.LENGTH_SHORT).show()
                
                // Trigger transcription
                transcribeRecording(uri)
            }
        }

        cleanupRecordingResources()
        statusTextView.text = "Not recording"
    }

    private fun transcribeRecording(uri: Uri) {
        transcriptionManager.transcribe(uri) { transcript ->
            if (transcript != null) {
                val prefs = getSharedPreferences("transcripts", Context.MODE_PRIVATE)
                prefs.edit().putString(uri.toString(), transcript).apply()
                Log.d("Transcription", "Saved with key: ${uri.toString()}")
            }
        }
    }

    private fun cleanupRecordingResources() {
        currentRecordingPfd?.close()
        currentRecordingPfd = null
        currentRecordingUri = null
    }

    override fun onResume() {
        super.onResume()
        if (hasPermissions()) {
            startRecording()
        }
    }

    override fun onPause() {
        super.onPause()
        stopRecording()
        finishAndRemoveTask()
    }
}
