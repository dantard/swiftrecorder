package ws.pomelo.swiftrecorder

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import ws.pomelo.whisper.Whisper
import java.io.File
import java.util.Locale

/**
 * Small recorder sheet over the chat app, opened from [WhatsAppAssistService]'s button. Records,
 * transcribes straight away (nothing is saved to the list) and hands the text back to be typed in.
 */
class QuickRecordActivity : AppCompatActivity() {

    private var recorder: MediaRecorder? = null
    private var startedAt = 0L
    private var cancelled = false
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var timer: TextView
    private lateinit var waveform: WaveformView
    private lateinit var progress: View
    private lateinit var doneButton: View
    private val clip get() = File(cacheDir, "quick-note.m4a")

    private val ticker = object : Runnable {
        override fun run() {
            val rec = recorder ?: return
            val s = (SystemClock.elapsedRealtime() - startedAt) / 1000
            timer.text = String.format(Locale.US, "%d:%02d", s / 60, s % 60)
            try { waveform.addAmplitude(rec.maxAmplitude) } catch (_: Exception) {}
            handler.postDelayed(this, 60)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_quick_record)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.quick_root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        status = findViewById(R.id.quickStatus)
        timer = findViewById(R.id.quickTimer)
        waveform = findViewById(R.id.quickWaveform)
        progress = findViewById(R.id.quickProgress)
        doneButton = findViewById(R.id.quickDone)

        findViewById<View>(R.id.quick_root).setOnClickListener { cancel() } // tap outside the sheet
        findViewById<View>(R.id.quickSheet).setOnClickListener { }
        findViewById<View>(R.id.quickCancel).setOnClickListener { cancel() }
        doneButton.setOnClickListener { stopAndTranscribe() }

        when {
            TranscriptionEngine.get(this) == TranscriptionEngine.NONE -> fail("Transcription is off in Settings")
            ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED -> fail("Open SwiftRecorder once to allow the microphone")
            else -> startRecording()
        }
    }

    private fun fail(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun startRecording() {
        try {
            recorder = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder())
                .apply {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setOutputFile(clip.path)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioSamplingRate(44100)
                    setAudioEncodingBitRate(64000)
                    setAudioChannels(1)
                    prepare()
                    start()
                }
        } catch (e: Exception) {
            recorder?.release()
            recorder = null
            fail("Can't record: ${e.message}")
            return
        }
        startedAt = SystemClock.elapsedRealtime()
        handler.post(ticker)
    }

    /** Stops the recorder; true if there is usable audio. */
    private fun stopRecorder(): Boolean {
        val rec = recorder ?: return false
        recorder = null
        handler.removeCallbacks(ticker)
        val length = SystemClock.elapsedRealtime() - startedAt
        val ok = try { rec.stop(); true } catch (_: RuntimeException) { false } finally { rec.release() }
        return ok && length >= 1000
    }

    private fun cancel() {
        cancelled = true
        stopRecorder()
        clip.delete()
        finish()
    }

    private fun stopAndTranscribe() {
        if (!stopRecorder()) {
            fail("Too short")
            return
        }
        status.text = "Transcribing…"
        timer.visibility = View.GONE
        waveform.visibility = View.GONE
        progress.visibility = View.VISIBLE
        doneButton.isEnabled = false

        val engine = TranscriptionEngine.get(this)
        val language = TranscriptionLanguage.get(this)
        Thread {
            val result = try {
                val audio = Uri.fromFile(clip)
                Result.success(
                    engine.provider?.let { CloudTranscriber(applicationContext, it).transcribe(audio, language.code) }
                        ?: Whisper.transcribe(applicationContext, audio, language.code, engine.model!!) { cancelled }
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
            clip.delete()
            runOnUiThread {
                if (cancelled || isDestroyed) return@runOnUiThread
                result.onSuccess { raw ->
                    val text = asMessage(raw)
                    if (!text.any { it.isLetterOrDigit() }) return@onSuccess fail("No speech detected")
                    val service = WhatsAppAssistService.instance
                    if (service != null) service.insertWhenReady(text)
                    else Toast.makeText(this, "Mic button is off", Toast.LENGTH_SHORT).show()
                    finish()
                }.onFailure { fail("Transcription failed: ${it.message}") }
            }
        }.start()
    }

    override fun onPause() {
        super.onPause()
        // Left for another app (or the screen went off): drop the note.
        if (!isFinishing) cancel()
    }
}
