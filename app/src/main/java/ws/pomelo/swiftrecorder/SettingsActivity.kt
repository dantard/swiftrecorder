package ws.pomelo.swiftrecorder

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.work.WorkInfo
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import ws.pomelo.whisper.Whisper
import ws.pomelo.whisper.WhisperModel
import java.io.File

/** Transcription settings, opened from the recordings list: the model and the spoken language. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var engineLayout: TextInputLayout
    private lateinit var engineMenu: MaterialAutoCompleteTextView
    private lateinit var languageLayout: TextInputLayout
    private lateinit var languageMenu: MaterialAutoCompleteTextView
    private var download: WorkInfo? = null
    private lateinit var speedTestButton: MaterialButton
    private lateinit var speedTestProgress: View
    private lateinit var speedTestResult: TextView
    @Volatile private var speedTestCancelled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_settings)

        val scroll = findViewById<ScrollView>(R.id.settingsScroll)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.settings_main)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(0, 0, 0, bars.bottom)
            insets
        }
        findViewById<View>(R.id.backButton).setOnClickListener { finish() }

        engineLayout = findViewById(R.id.engineMenuLayout)
        engineMenu = findViewById(R.id.engineMenu)
        languageLayout = findViewById(R.id.languageMenuLayout)
        languageMenu = findViewById(R.id.languageMenu)

        speedTestButton = findViewById(R.id.speedTestButton)
        speedTestProgress = findViewById(R.id.speedTestProgress)
        speedTestResult = findViewById(R.id.speedTestResult)
        speedTestButton.setOnClickListener { runSpeedTest() }

        engineMenu.setOnItemClickListener { _, _, position, _ ->
            val engine = TranscriptionEngine.entries[position]
            TranscriptionEngine.set(this, engine)
            val model = engine.whisperModel
            when {
                model == null -> ModelDownloadWorker.cancel(this)
                !Whisper.isModelDownloaded(this, model) -> ModelDownloadWorker.enqueue(this, model)
            }
            speedTestResult.visibility = View.GONE // it was for the previous model
            showEngineDetail()
        }
        // Download progress of the chosen model, under the dropdown.
        ModelDownloadWorker.observe(this).observe(this) { infos ->
            download = infos.lastOrNull()
            showEngineDetail()
        }
        languageMenu.setOnItemClickListener { _, _, position, _ ->
            val language = TranscriptionLanguage.entries[position]
            TranscriptionLanguage.set(this, language)
            languageLayout.helperText = languageDetail(language)
        }
    }

    // Refreshed on every resume so "downloaded" stays current.
    override fun onResume() {
        super.onResume()
        val engine = TranscriptionEngine.get(this)
        engineMenu.setAdapter(Options(this, TranscriptionEngine.entries.map { it.label }) {
            isAvailable(TranscriptionEngine.entries[it])
        })
        engineMenu.setText(engine.label, false)
        showEngineDetail()

        val language = TranscriptionLanguage.get(this)
        languageMenu.setAdapter(Options(this, TranscriptionLanguage.entries.map { it.label }) { true })
        languageMenu.setText(language.label, false)
        languageLayout.helperText = languageDetail(language)
    }

    private fun showEngineDetail() {
        val engine = TranscriptionEngine.get(this)
        engineLayout.helperText = downloadStatus(engine) ?: engineDetail(engine)
        // The speed test is for on-device models that are ready (and not while one is running).
        val model = engine.whisperModel
        speedTestButton.isEnabled = model != null && Whisper.isDeviceSupported() &&
            Whisper.isModelDownloaded(this, model) && speedTestProgress.visibility != View.VISIBLE
    }

    override fun onDestroy() {
        speedTestCancelled = true
        super.onDestroy()
    }

    /**
     * Transcribes a bundled 11 s English clip with the chosen model, the same way recordings are
     * (separate process, model load included), and shows the time and the text.
     */
    private fun runSpeedTest() {
        val model = TranscriptionEngine.get(this).whisperModel ?: return
        speedTestProgress.visibility = View.VISIBLE
        speedTestResult.visibility = View.GONE
        showEngineDetail()
        Thread {
            val result = try {
                val clip = File(cacheDir, SPEED_TEST_ASSET)
                if (!clip.isFile) assets.open(SPEED_TEST_ASSET).use { input -> clip.outputStream().use { input.copyTo(it) } }
                val start = SystemClock.elapsedRealtime()
                val text = Whisper.transcribe(applicationContext, Uri.fromFile(clip), "en", model) { speedTestCancelled }
                val seconds = (SystemClock.elapsedRealtime() - start) / 1000.0
                "%s: %.1f s of audio in %.1f s (%.1f× real time)\n“%s”".format(
                    model.displayName, SPEED_TEST_SECONDS, seconds, SPEED_TEST_SECONDS / seconds, text
                )
            } catch (e: Exception) {
                "Speed test failed: ${e.message}"
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                speedTestProgress.visibility = View.GONE
                speedTestResult.text = result
                speedTestResult.visibility = View.VISIBLE
                showEngineDetail()
            }
        }.start()
    }

    /** The chosen model's download state, while one is pending, running or has failed. */
    private fun downloadStatus(engine: TranscriptionEngine): String? {
        val info = download ?: return null
        val model = engine.whisperModel ?: return null
        if (ModelDownloadWorker.modelOf(info) != model || Whisper.isModelDownloaded(this, model)) return null
        val size = "${(model.sizeBytes + 500_000) / 1_000_000} MB"
        return when (info.state) {
            WorkInfo.State.RUNNING -> when (val percent = info.progress.getInt(ModelDownloadWorker.KEY_PERCENT, 0)) {
                100 -> "Checking download…" // SHA-256 of the whole file before installing it
                else -> "Downloading $size… $percent%"
            }
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "Download ($size) waiting for a connection…"
            WorkInfo.State.FAILED -> "Download failed: choose the model again to retry"
            else -> null
        }
    }

    private fun engineDetail(engine: TranscriptionEngine): String {
        val model = engine.whisperModel ?: return if (BuildConfig.TRANSCRIPTION_API_KEY.isBlank()) {
            "Not available: no API key in this build"
        } else {
            "Most accurate · needs internet"
        }
        if (!Whisper.isDeviceSupported()) return "Not supported on this phone"
        val quality = when (model) {
            WhisperModel.TINY -> "fastest, least accurate"
            WhisperModel.BASE -> "balanced"
            WhisperModel.SMALL -> "most accurate, several times slower"
        }
        val state = if (Whisper.isModelDownloaded(this, model)) "downloaded" else "downloads on first use"
        return "${(model.sizeBytes + 500_000) / 1_000_000} MB · $quality · $state"
    }

    private fun languageDetail(language: TranscriptionLanguage) =
        if (language == TranscriptionLanguage.AUTO) "Slower on-device; less reliable with short notes" else null

    private fun isAvailable(engine: TranscriptionEngine) =
        if (engine.isLocal) Whisper.isDeviceSupported() else BuildConfig.TRANSCRIPTION_API_KEY.isNotBlank()

    companion object {
        /** JFK's "ask not what your country can do for you" (public domain), as used by whisper.cpp. */
        private const val SPEED_TEST_ASSET = "speed-test.wav"
        private const val SPEED_TEST_SECONDS = 11.0
    }

    /** Dropdown items; unavailable ones are greyed out and can't be picked. No filtering. */
    private class Options(context: Context, items: List<String>, private val available: (Int) -> Boolean) :
        ArrayAdapter<String>(context, android.R.layout.simple_list_item_1, items) {

        override fun isEnabled(position: Int) = available(position)

        override fun areAllItemsEnabled() = false

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            super.getView(position, convertView, parent).apply { alpha = if (available(position)) 1f else 0.4f }

        // AutoCompleteTextView filters by the current text; always show every option.
        override fun getFilter() = object : android.widget.Filter() {
            override fun performFiltering(constraint: CharSequence?) = FilterResults()
            override fun publishResults(constraint: CharSequence?, results: FilterResults?) = notifyDataSetChanged()
        }
    }
}
