package ws.pomelo.swiftrecorder

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.widget.Button
import com.google.android.material.button.MaterialButton
import android.widget.TextView
import android.widget.Toast
import ws.pomelo.whisper.Whisper
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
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
    // The permission dialog pauses this activity; don't treat that as "user left".
    private var awaitingPermission = false
    private lateinit var statusTextView: TextView
    private lateinit var timerText: TextView
    private lateinit var waveform: WaveformView
    private lateinit var pulseRing: View
    private lateinit var micCircle: View
    private lateinit var statusDot: View
    private var pulseAnimator: AnimatorSet? = null
    private var dotAnimator: ObjectAnimator? = null
    private val uiHandler = Handler(Looper.getMainLooper())

    // Updates the timer and waveform ~16x per second while recording.
    private val ticker = object : Runnable {
        override fun run() {
            val rec = recorder ?: return
            val elapsed = (System.currentTimeMillis() - recordingStartTime) / 1000
            timerText.text = String.format(Locale.US, "%02d:%02d", elapsed / 60, elapsed % 60)
            try { waveform.addAmplitude(rec.maxAmplitude) } catch (_: Exception) {}
            uiHandler.postDelayed(this, 60)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        allowOverLockScreen()
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        statusTextView = findViewById(R.id.statusTextView)
        timerText = findViewById(R.id.timerText)
        waveform = findViewById(R.id.waveform)
        pulseRing = findViewById(R.id.pulseRing)
        micCircle = findViewById(R.id.micCircle)
        statusDot = findViewById(R.id.statusDot)
        
        val languageButton = findViewById<MaterialButton>(R.id.languageButton)
        languageButton.text = TranscriptionLanguage.get(this).short
        languageButton.setOnClickListener {
            TranscriptionLanguage.showPicker(this, "Spoken language", TranscriptionLanguage.get(this)) {
                TranscriptionLanguage.set(this, it)
                languageButton.text = it.short
            }
        }

        val engineButton = findViewById<MaterialButton>(R.id.engineButton)
        showEngine(engineButton, TranscriptionEngine.get(this))
        engineButton.setOnClickListener {
            TranscriptionEngine.showPicker(this, TranscriptionEngine.get(this)) {
                TranscriptionEngine.set(this, it)
                showEngine(engineButton, it)
                if (it == TranscriptionEngine.LOCAL) explainLocalEngine()
            }
        }

        findViewById<Button>(R.id.finishButton).setOnClickListener {
            stopAndFinish()
        }

        if (!hasPermissions()) {
            awaitingPermission = true
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_RECORD_AUDIO_PERMISSION
            )
        }
    }

    private fun explainLocalEngine() {
        val message = when {
            !Whisper.isDeviceSupported() -> "On-device transcription isn't supported on this phone: Groq will be used"
            !Whisper.isModelDownloaded(this) ->
                "The first on-device transcription downloads the Whisper model (${Whisper.MODEL_SIZE_BYTES / 1_000_000} MB)"
            else -> return
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun showEngine(button: MaterialButton, engine: TranscriptionEngine) {
        button.text = engine.short
        button.setIconResource(if (engine == TranscriptionEngine.LOCAL) R.drawable.ic_smartphone else R.drawable.ic_cloud)
    }

    /** Start recording straight from the lock screen (double-press power) without unlocking. */
    private fun allowOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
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
            awaitingPermission = false
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startRecording()
            } else {
                Toast.makeText(this, "Permission denied", Toast.LENGTH_SHORT).show()
                statusTextView.text = "Microphone permission denied"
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
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(64000) // ~0.5 MB/min: plenty for voice, keeps files under the 25 MB API limit (~50 min)
                setAudioChannels(1)

                prepare()
                start()
                recordingStartTime = System.currentTimeMillis()
                statusTextView.text = "Recording"
                setRecordingUi(true)
                Log.d(LOG_TAG, "Recording started to URI: $uri")
            }
        } catch (e: Exception) {
            Log.e(LOG_TAG, "startRecording failed", e)
            statusTextView.text = "Recording failed to start"
            setRecordingUi(false)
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
        setRecordingUi(false)
    }

    private fun setRecordingUi(recording: Boolean) {
        pulseAnimator?.cancel()
        dotAnimator?.cancel()
        uiHandler.removeCallbacks(ticker)

        // Keep the display on while recording: only a power press (or leaving) should stop it,
        // never the screen timeout.
        if (recording) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        if (!recording) {
            pulseRing.alpha = 0f
            micCircle.scaleX = 1f
            micCircle.scaleY = 1f
            statusDot.alpha = 0.3f
            return
        }

        waveform.clear()
        uiHandler.post(ticker)

        // Ring expands outward and fades, like a sonar ping.
        pulseAnimator = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(pulseRing, View.SCALE_X, 0.9f, 1.45f).repeating(),
                ObjectAnimator.ofFloat(pulseRing, View.SCALE_Y, 0.9f, 1.45f).repeating(),
                ObjectAnimator.ofFloat(pulseRing, View.ALPHA, 0.45f, 0f).repeating(),
                ObjectAnimator.ofFloat(micCircle, View.SCALE_X, 1f, 1.04f).breathing(),
                ObjectAnimator.ofFloat(micCircle, View.SCALE_Y, 1f, 1.04f).breathing()
            )
            start()
        }
        dotAnimator = ObjectAnimator.ofFloat(statusDot, View.ALPHA, 1f, 0.2f).apply {
            duration = 700
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun ObjectAnimator.repeating() = apply {
        duration = 1600
        interpolator = DecelerateInterpolator()
        repeatCount = ValueAnimator.INFINITE
    }

    private fun ObjectAnimator.breathing() = apply {
        duration = 800
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
    }

    private fun transcribeRecording(uri: Uri) {
        TranscriptionWorker.enqueue(applicationContext, uri)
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
        if (awaitingPermission) return
        stopRecording()
        finishAndRemoveTask()
    }
}
