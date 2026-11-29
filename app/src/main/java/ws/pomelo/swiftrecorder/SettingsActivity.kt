package ws.pomelo.swiftrecorder

import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.view.ViewGroup
import android.widget.RadioGroup
import android.widget.ScrollView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import com.google.android.material.radiobutton.MaterialRadioButton
import ws.pomelo.whisper.Whisper
import ws.pomelo.whisper.WhisperModel

/** Transcription settings, opened from the recordings list: the model and the spoken language. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var engineGroup: RadioGroup
    private lateinit var languageGroup: RadioGroup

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

        engineGroup = findViewById(R.id.engineGroup)
        languageGroup = findViewById(R.id.languageGroup)
    }

    private val onEngineChosen = RadioGroup.OnCheckedChangeListener { _, id ->
        TranscriptionEngine.entries.getOrNull(id)?.let { TranscriptionEngine.set(this, it) }
    }

    private val onLanguageChosen = RadioGroup.OnCheckedChangeListener { _, id ->
        TranscriptionLanguage.entries.getOrNull(id)?.let { TranscriptionLanguage.set(this, it) }
    }

    // Rebuilt on every resume so "downloaded" stays current.
    override fun onResume() {
        super.onResume()
        fill(engineGroup, TranscriptionEngine.entries, TranscriptionEngine.get(this), onEngineChosen) {
            it.label to engineDetail(it)
        }
        fill(languageGroup, TranscriptionLanguage.entries, TranscriptionLanguage.get(this), onLanguageChosen) {
            it.label to if (it == TranscriptionLanguage.AUTO) "Slower on-device; less reliable with short notes" else null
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

    /** One radio button per entry; the button id is the entry's ordinal. */
    private fun <T : Enum<T>> fill(
        group: RadioGroup,
        entries: List<T>,
        current: T,
        listener: RadioGroup.OnCheckedChangeListener,
        text: (T) -> Pair<String, String?>,
    ) {
        group.setOnCheckedChangeListener(null)
        group.removeAllViews()
        val secondary = MaterialColors.getColor(group, MaterialR.attr.colorOnSurfaceVariant)
        for (entry in entries) {
            val (label, detail) = text(entry)
            val content = SpannableStringBuilder(label)
            if (detail != null) {
                val start = content.length
                content.append("\n").append(detail)
                content.setSpan(RelativeSizeSpan(0.85f), start, content.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                content.setSpan(ForegroundColorSpan(secondary), start, content.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val button = MaterialRadioButton(this).apply {
                id = entry.ordinal
                this.text = content
                isEnabled = !(entry is TranscriptionEngine && !isAvailable(entry))
                minHeight = (48 * resources.displayMetrics.density).toInt()
                setPadding(paddingLeft, paddingTop + 8, paddingRight, paddingBottom + 8)
            }
            group.addView(button, RadioGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        group.check(current.ordinal)
        group.setOnCheckedChangeListener(listener)
    }

    private fun isAvailable(engine: TranscriptionEngine) =
        if (engine.isLocal) Whisper.isDeviceSupported() else BuildConfig.TRANSCRIPTION_API_KEY.isNotBlank()
}
