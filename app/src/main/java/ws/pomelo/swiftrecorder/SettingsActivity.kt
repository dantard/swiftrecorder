package ws.pomelo.swiftrecorder

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ScrollView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import ws.pomelo.whisper.Whisper
import ws.pomelo.whisper.WhisperModel

/** Transcription settings, opened from the recordings list: the model and the spoken language. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var engineLayout: TextInputLayout
    private lateinit var engineMenu: MaterialAutoCompleteTextView
    private lateinit var languageLayout: TextInputLayout
    private lateinit var languageMenu: MaterialAutoCompleteTextView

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

        engineMenu.setOnItemClickListener { _, _, position, _ ->
            val engine = TranscriptionEngine.entries[position]
            TranscriptionEngine.set(this, engine)
            engineLayout.helperText = engineDetail(engine)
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
        engineLayout.helperText = engineDetail(engine)

        val language = TranscriptionLanguage.get(this)
        languageMenu.setAdapter(Options(this, TranscriptionLanguage.entries.map { it.label }) { true })
        languageMenu.setText(language.label, false)
        languageLayout.helperText = languageDetail(language)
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
