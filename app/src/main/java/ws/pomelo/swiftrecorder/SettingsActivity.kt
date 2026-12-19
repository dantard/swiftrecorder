package ws.pomelo.swiftrecorder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.WindowInsetsCompat
import androidx.work.WorkInfo
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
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
    private lateinit var applyButton: MaterialButton
    private lateinit var apiKeyLayout: TextInputLayout
    private lateinit var apiKeyInput: TextInputEditText
    // The model the dropdown shows; saved (and downloaded) only on Apply. Language saves at once.
    private lateinit var pendingEngine: TranscriptionEngine
    // Speed test: record a clip here, then transcribe it with the chosen model.
    private lateinit var recordTestButton: MaterialButton
    private lateinit var retestButton: MaterialButton
    private lateinit var speedTestProgress: View
    private lateinit var speedTestResult: TextView
    private lateinit var speedTestTranscript: TextView
    @Volatile private var speedTestCancelled = false
    private var testRecorder: MediaRecorder? = null
    private var testRecordStart = 0L
    private var testClipMs = 0L // length of the recorded clip; 0 = none yet
    private val testClip get() = File(cacheDir, "speed-test.m4a")
    private val handler = Handler(Looper.getMainLooper())
    private val recordTick = object : Runnable {
        override fun run() {
            val elapsed = SystemClock.elapsedRealtime() - testRecordStart
            if (elapsed >= MAX_TEST_MS) {
                stopTestRecording(transcribe = true)
                return
            }
            recordTestButton.text = "Stop · 0:%02d".format(elapsed / 1000)
            handler.postDelayed(this, 250)
        }
    }
    private val requestMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startTestRecording()
    }

    private lateinit var assistSwitch: com.google.android.material.materialswitch.MaterialSwitch
    private lateinit var batteryButton: MaterialButton

    private val ignoresBatteryOptimizations
        get() = getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    /**
     * Not yet unrestricted: Android's "stop optimizing battery usage?" dialog (on Samsung this sets
     * Battery to Unrestricted). Already unrestricted: App info, where Battery and Samsung's
     * sleeping-apps options are.
     */
    @android.annotation.SuppressLint("BatteryLife")
    private fun openBatterySettings() {
        val request = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:$packageName"))
        val appInfo = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.fromParts("package", packageName, null))
        try {
            startActivity(if (ignoresBatteryOptimizations) appInfo else request)
        } catch (e: android.content.ActivityNotFoundException) {
            startActivity(appInfo)
        }
    }

    private fun updateBatteryButton() {
        batteryButton.text = if (ignoresBatteryOptimizations) "Battery: unrestricted ✓" else "Battery: don't stop the mic button"
    }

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
        assistSwitch = findViewById(R.id.assistSwitch)
        assistSwitch.setOnClickListener {
            if (assistSwitch.isChecked) {
                // Only the user can turn an accessibility service on, in Settings.
                assistSwitch.isChecked = false
                startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } else {
                WhatsAppAssistService.instance?.disableSelf()
                assistSwitch.postDelayed({ assistSwitch.isChecked = WhatsAppAssistService.isEnabled(this) }, 500)
            }
        }
        findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.assistPosition).apply {
            check(if (WhatsAppAssistService.isFixed(this@SettingsActivity)) R.id.positionFixed else R.id.positionFollow)
            addOnButtonCheckedListener { _, id, checked ->
                if (checked) WhatsAppAssistService.setFixed(this@SettingsActivity, id == R.id.positionFixed)
            }
        }
        val appsBox = findViewById<com.google.android.material.chip.ChipGroup>(R.id.assistApps)
        val enabledApps = AssistApps.enabled(this)
        for (app in AssistApps.installed(this)) {
            val chip = layoutInflater.inflate(R.layout.item_app_chip, appsBox, false) as com.google.android.material.chip.Chip
            chip.text = app.label
            chip.isChecked = app.packageName in enabledApps
            chip.setOnCheckedChangeListener { _, on -> AssistApps.setEnabled(this, app.packageName, on) }
            appsBox.addView(chip)
        }
        findViewById<View>(R.id.assistAppInfoButton).setOnClickListener {
            startActivity(
                android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(android.net.Uri.fromParts("package", packageName, null))
            )
        }

        batteryButton = findViewById(R.id.batteryButton)
        batteryButton.setOnClickListener { openBatterySettings() }

        engineLayout = findViewById(R.id.engineMenuLayout)
        engineMenu = findViewById(R.id.engineMenu)
        languageLayout = findViewById(R.id.languageMenuLayout)
        languageMenu = findViewById(R.id.languageMenu)

        recordTestButton = findViewById(R.id.recordTestButton)
        retestButton = findViewById(R.id.retestButton)
        speedTestProgress = findViewById(R.id.speedTestProgress)
        speedTestResult = findViewById(R.id.speedTestResult)
        speedTestTranscript = findViewById(R.id.speedTestTranscript)
        recordTestButton.setOnClickListener {
            when {
                testRecorder != null -> stopTestRecording(transcribe = true)
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED -> startTestRecording()
                else -> requestMic.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        retestButton.setOnClickListener { runSpeedTest() }

        pendingEngine = TranscriptionEngine.get(this)
        applyButton = findViewById(R.id.applyButton)
        applyButton.setOnClickListener { apply() }
        apiKeyLayout = findViewById(R.id.apiKeyLayout)
        apiKeyInput = findViewById(R.id.apiKeyInput)
        apiKeyInput.doAfterTextChanged {
            apiKeyLayout.error = null
            refresh()
        }
        engineMenu.setOnItemClickListener { _, _, position, _ ->
            pendingEngine = TranscriptionEngine.entries[position]
            showApiKeyField()
            refresh()
        }
        showApiKeyField()
        languageMenu.setOnItemClickListener { _, _, position, _ ->
            val language = TranscriptionLanguage.entries[position]
            TranscriptionLanguage.set(this, language)
            languageLayout.helperText = languageDetail(language)
        }
        // Download progress of the applied model, under the dropdown.
        ModelDownloadWorker.observe(this).observe(this) { infos ->
            download = infos.lastOrNull()
            refresh()
        }
    }

    /** Online options need their API key: the field shows the saved one for that provider. */
    private fun showApiKeyField() {
        val provider = pendingEngine.provider
        apiKeyLayout.visibility = if (provider != null) View.VISIBLE else View.GONE
        if (provider != null) {
            apiKeyLayout.hint = "${provider.displayName} API key"
            apiKeyLayout.placeholderText = provider.keyHint
            apiKeyLayout.error = null
            apiKeyInput.setText(provider.apiKey(this))
        }
    }

    private val typedKey get() = apiKeyInput.text?.toString()?.trim().orEmpty()

    /** Saves the chosen option: an online one with its API key; an on-device model is downloaded if needed. */
    private fun apply() {
        val provider = pendingEngine.provider
        val model = pendingEngine.model
        if (provider != null) {
            if (typedKey.isEmpty()) {
                apiKeyLayout.error = "Required"
                return
            }
            provider.setApiKey(this, typedKey)
        } else if (model != null && !Whisper.isModelDownloaded(this, model)) {
            ModelDownloadWorker.enqueue(this, model)
        }
        TranscriptionEngine.set(this, pendingEngine)
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(apiKeyInput.windowToken, 0)
        apiKeyInput.clearFocus()
        refresh()
    }

    private val hasChanges get() = pendingEngine != TranscriptionEngine.get(this) ||
        pendingEngine.provider?.let { typedKey != it.apiKey(this) } == true

    // Refreshed on every resume so "downloaded" stays current.
    override fun onResume() {
        super.onResume()
        engineMenu.setAdapter(Options(this, TranscriptionEngine.entries.map { it.label }) {
            TranscriptionEngine.entries[it].model == null || Whisper.isDeviceSupported()
        })
        engineMenu.setText(pendingEngine.label, false)
        languageMenu.setAdapter(Options(this, TranscriptionLanguage.entries.map { it.label }) { true })
        val language = TranscriptionLanguage.get(this)
        languageMenu.setText(language.label, false)
        languageLayout.helperText = languageDetail(language)
        assistSwitch.isChecked = WhatsAppAssistService.isEnabled(this)
        updateBatteryButton()
        refresh()
    }

    private fun refresh() {
        // For the applied model, its download state; for a not yet applied one, what applying means.
        engineLayout.helperText =
            (if (pendingEngine == TranscriptionEngine.get(this)) downloadStatus(pendingEngine) else null)
                ?: engineDetail(pendingEngine)
        applyButton.isEnabled = hasChanges
        updateSpeedTestButtons()
    }

    /** The speed test needs the applied option ready (model downloaded, or API key saved). */
    private fun updateSpeedTestButtons() {
        val engine = TranscriptionEngine.get(this)
        val model = engine.model
        val usable = engine.provider?.let { it.apiKey(this).isNotEmpty() }
            ?: (model != null && Whisper.isDeviceSupported() && Whisper.isModelDownloaded(this, model))
        val ready = usable && !hasChanges
        val transcribing = speedTestProgress.visibility == View.VISIBLE
        val recording = testRecorder != null
        recordTestButton.isEnabled = recording || (ready && !transcribing)
        retestButton.isEnabled = ready && !transcribing && !recording && testClipMs > 0
        if (!recording) recordTestButton.text = "Record"
    }

    override fun onPause() {
        stopTestRecording(transcribe = false) // don't keep the mic when leaving
        super.onPause()
    }

    override fun onDestroy() {
        speedTestCancelled = true
        super.onDestroy()
    }

    private fun startTestRecording() {
        try {
            testRecorder = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder())
                .apply {
                    // Same format as real recordings.
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setOutputFile(testClip.path)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioSamplingRate(44100)
                    setAudioEncodingBitRate(64000)
                    setAudioChannels(1)
                    prepare()
                    start()
                }
        } catch (e: Exception) {
            testRecorder?.release()
            testRecorder = null
            showSpeedResult("Can't record: ${e.message}")
            return
        }
        testRecordStart = SystemClock.elapsedRealtime()
        testClipMs = 0
        speedTestResult.visibility = View.GONE
        speedTestTranscript.visibility = View.GONE
        handler.post(recordTick)
        updateSpeedTestButtons()
    }

    private fun stopTestRecording(transcribe: Boolean) {
        val recorder = testRecorder ?: return
        testRecorder = null
        handler.removeCallbacks(recordTick)
        val length = SystemClock.elapsedRealtime() - testRecordStart
        val saved = try {
            recorder.stop()
            true
        } catch (_: RuntimeException) { // stopped right after starting: no audio
            false
        } finally {
            recorder.release()
        }
        testClipMs = if (saved && length >= MIN_TEST_MS) length else 0
        updateSpeedTestButtons()
        when {
            !transcribe -> {}
            testClipMs == 0L -> showSpeedResult("Too short")
            else -> runSpeedTest()
        }
    }

    /**
     * Transcribes the recorded clip with the applied option and language, the same way recordings
     * are (on-device: separate process, model load included; online: upload included), and shows
     * the time and the text.
     */
    private fun runSpeedTest() {
        val engine = TranscriptionEngine.get(this)
        val language = TranscriptionLanguage.get(this)
        val clipSeconds = testClipMs / 1000.0
        speedTestProgress.visibility = View.VISIBLE
        speedTestResult.visibility = View.GONE
        speedTestTranscript.visibility = View.GONE
        updateSpeedTestButtons()
        Thread {
            val (summary, transcript) = try {
                val start = SystemClock.elapsedRealtime()
                val clip = Uri.fromFile(testClip)
                val text = engine.provider?.let { CloudTranscriber(applicationContext, it).transcribe(clip, language.code) }
                    ?: Whisper.transcribe(applicationContext, clip, language.code, engine.model!!) { speedTestCancelled }
                val seconds = (SystemClock.elapsedRealtime() - start) / 1000.0
                "%s · %s: %.1f s → %.1f s (%.1f×)".format(
                    engine.label, language.label, clipSeconds, seconds, clipSeconds / seconds
                ) to text.ifBlank { "(no speech detected)" }
            } catch (e: Exception) {
                "Failed: ${e.message}" to null
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                speedTestProgress.visibility = View.GONE
                showSpeedResult(summary, transcript)
                updateSpeedTestButtons()
            }
        }.start()
    }

    /** [transcript], if any, goes in a box under the summary line. */
    private fun showSpeedResult(text: String, transcript: String? = null) {
        speedTestResult.text = text
        speedTestResult.visibility = View.VISIBLE
        speedTestTranscript.text = transcript
        speedTestTranscript.visibility = if (transcript != null) View.VISIBLE else View.GONE
    }

    /** The chosen model's download state, while one is pending, running or has failed. */
    private fun downloadStatus(engine: TranscriptionEngine): String? {
        val info = download ?: return null
        val model = engine.model ?: return null
        if (ModelDownloadWorker.modelOf(info) != model || Whisper.isModelDownloaded(this, model)) return null
        val size = "${(model.sizeBytes + 500_000) / 1_000_000} MB"
        return when (info.state) {
            WorkInfo.State.RUNNING -> when (val percent = info.progress.getInt(ModelDownloadWorker.KEY_PERCENT, 0)) {
                100 -> "Checking download…" // SHA-256 of the whole file before installing it
                else -> "Downloading $size… $percent%"
            }
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "Waiting for connection…"
            WorkInfo.State.FAILED -> "Download failed"
            else -> null
        }
    }

    private fun engineDetail(engine: TranscriptionEngine): String {
        if (engine == TranscriptionEngine.NONE) return "Recordings are only saved"
        engine.provider?.let { return "${it.model} · needs internet" }
        val model = engine.model!!
        if (!Whisper.isDeviceSupported()) return "Not supported on this phone"
        val quality = when (model) {
            WhisperModel.TINY -> "fastest"
            WhisperModel.BASE -> "balanced"
            WhisperModel.SMALL -> "most accurate, slow"
        }
        val state = when {
            model.isBundled -> "built in"
            Whisper.isModelDownloaded(this, model) -> "downloaded"
            else -> "not downloaded"
        }
        return "${(model.sizeBytes + 500_000) / 1_000_000} MB · $quality · $state"
    }

    private fun languageDetail(language: TranscriptionLanguage) =
        if (language == TranscriptionLanguage.AUTO) "Slower" else null


    companion object {
        private const val MAX_TEST_MS = 30_000L
        private const val MIN_TEST_MS = 1_000L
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
