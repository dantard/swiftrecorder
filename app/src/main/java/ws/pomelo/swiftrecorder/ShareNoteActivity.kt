package ws.pomelo.swiftrecorder

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** A chat message, not a sentence: drop the final full stop (keeps "?", "!" and "..."). */
fun asMessage(transcript: String): String {
    val t = transcript.trim()
    return if (t.endsWith(".") && !t.endsWith("..")) t.dropLast(1).trimEnd() else t
}

/**
 * Opened by the recorder's share button: waits for the note's transcript, lets the user edit it,
 * then shares it. Shared or closed, the note is not kept; only leaving the screen keeps it.
 */
class ShareNoteActivity : AppCompatActivity() {

    private lateinit var uri: Uri
    private lateinit var store: TranscriptStore
    private lateinit var status: TextView
    private lateinit var statusDetail: TextView
    private lateinit var progress: View
    private lateinit var waiting: View
    private lateinit var message: View
    private lateinit var text: TextView
    private lateinit var shareButton: View
    private var shareSheetOpen = false
    private var shared = false // an app was picked in the share sheet

    // The share sheet reports the app picked; backing out of it reports nothing.
    private val chosenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (shared) return
            shared = true
            discardNote()
        }
    }

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> update() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        enableEdgeToEdge()
        setContentView(R.layout.activity_share_note)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.share_main)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }

        uri = intent.data ?: run { finish(); return }
        store = TranscriptStore(this)
        status = findViewById(R.id.shareStatus)
        statusDetail = findViewById(R.id.shareStatusDetail)
        progress = findViewById(R.id.shareProgress)
        waiting = findViewById(R.id.shareWaiting)
        message = findViewById(R.id.shareMessage)
        text = findViewById(R.id.shareText)
        shareButton = findViewById(R.id.shareSendButton)

        findViewById<View>(R.id.shareCloseButton).setOnClickListener {
            discardNote()
            finishAndRemoveTask()
        }
        shareButton.setOnClickListener { share() }

        ContextCompat.registerReceiver(
            this, chosenReceiver, IntentFilter(ACTION_CHOSEN), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        store.registerListener(listener)
        requestUnlock() // while it transcribes, so Share goes straight through later
        update()
    }

    private fun update() {
        if (message.visibility == View.VISIBLE) return // already editing
        when (val s = store.get(uri)) {
            is TranscriptStore.Status.Done -> {
                val transcript = asMessage(s.text)
                if (!transcript.any { it.isLetterOrDigit() }) {
                    showProblem("No speech detected", "There is nothing to share")
                    return
                }
                text.text = transcript
                waiting.visibility = View.GONE
                message.visibility = View.VISIBLE
                shareButton.isEnabled = true
            }
            is TranscriptStore.Status.Failed -> showProblem("Transcription failed", s.reason)
            else -> status.text = "Transcribing…"
        }
    }

    private fun showProblem(title: String, detail: String) {
        progress.visibility = View.GONE
        status.text = title
        statusDetail.text = detail
        statusDetail.visibility = View.VISIBLE
    }

    private fun requestUnlock(then: () -> Unit = {}) {
        val keyguard = getSystemService<KeyguardManager>()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || keyguard == null || !keyguard.isKeyguardLocked) {
            then()
            return
        }
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = then()
        })
    }

    private fun share() {
        val message = text.text.toString().trim()
        if (message.isEmpty()) return
        requestUnlock {
            shareSheetOpen = true
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, message)
            }
            // Mutable: the system adds the chosen app to it.
            val onChosen = PendingIntent.getBroadcast(
                this, 0, Intent(ACTION_CHOSEN).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            )
            startActivity(Intent.createChooser(send, null, onChosen.intentSender))
        }
    }

    /** Deletes the recording and its transcript: it doesn't go to the list. */
    private fun discardNote() {
        store.unregisterListener(listener)
        TranscriptionWorker.cancel(applicationContext, uri)
        try {
            contentResolver.delete(uri, null, null)
        } catch (e: Exception) {
            Log.e(TAG, "Could not delete $uri", e)
        }
        store.remove(uri)
    }

    override fun onResume() {
        super.onResume()
        if (!shareSheetOpen) return
        shareSheetOpen = false
        // Back after sharing: all done. Backed out of the share sheet: keep editing.
        if (shared) finishAndRemoveTask()
    }

    override fun onStop() {
        super.onStop()
        // Screen off or app left before sharing: close, and the note stays in the list.
        if (!shareSheetOpen && !shared && !isFinishing) finishAndRemoveTask()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::store.isInitialized) {
            store.unregisterListener(listener)
            unregisterReceiver(chosenReceiver)
        }
    }

    private companion object {
        const val TAG = "ShareNote"
        const val ACTION_CHOSEN = "ws.pomelo.swiftrecorder.SHARE_TARGET_CHOSEN"
    }
}
