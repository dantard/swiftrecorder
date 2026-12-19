package ws.pomelo.swiftrecorder

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.provider.ContactsContract
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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
    private lateinit var contacts: FrequentContacts
    private var pickingContact = false // contact picker on top: not "leaving"
    private lateinit var contactsRow: LinearLayout

    // System contact picker: grants access to the picked number only, no contacts permission.
    private val pickContact = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        pickingContact = false
        val picked = result.data?.data ?: return@registerForActivityResult
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        contentResolver.query(picked, projection, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use
            val name = c.getString(0) ?: return@use
            val phone = c.getString(1)?.let(FrequentContacts::normalize)
            if (phone == null) {
                Toast.makeText(this, "That contact has no usable phone number", Toast.LENGTH_SHORT).show()
                return@use
            }
            askApp(name, phone)
        }
    }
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
        contacts = FrequentContacts(this)
        contactsRow = findViewById(R.id.contactsRow)
        showContacts()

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

    private fun showContacts() {
        contactsRow.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for (contact in contacts.all()) {
            val item = inflater.inflate(R.layout.item_contact, contactsRow, false)
            item.findViewById<TextView>(R.id.contactInitials).text = initials(contact.name)
            item.findViewById<TextView>(R.id.contactName).text = contact.name.substringBefore(' ')
            item.findViewById<ImageView>(R.id.contactBadge).apply {
                setImageResource(contact.app.badge)
                backgroundTintList = android.content.res.ColorStateList.valueOf(contact.app.color)
                visibility = View.VISIBLE
            }
            item.contentDescription = "${contact.name}, ${contact.app.label}"
            item.setOnClickListener { sendTo(contact) }
            item.setOnLongClickListener {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Remove ${contact.name} (${contact.app.label})?")
                    .setMessage("It will no longer appear here. Your phone's contacts are not changed.")
                    .setPositiveButton("Remove") { _, _ -> contacts.remove(contact); showContacts() }
                    .setNegativeButton("Cancel", null)
                    .show()
                true
            }
            contactsRow.addView(item)
        }
        val add = inflater.inflate(R.layout.item_contact, contactsRow, false)
        add.findViewById<ImageView>(R.id.contactIcon).apply {
            setImageResource(R.drawable.ic_add)
            visibility = View.VISIBLE
        }
        add.findViewById<TextView>(R.id.contactName).text = "Add"
        add.setOnClickListener {
            requestUnlock {
                try {
                    pickingContact = true
                    pickContact.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
                } catch (_: ActivityNotFoundException) {
                    pickingContact = false
                    Toast.makeText(this, "No contacts app found", Toast.LENGTH_SHORT).show()
                }
            }
        }
        contactsRow.addView(add)
    }

    /** Which app to reach this person with (only installed ones). */
    private fun askApp(name: String, phone: String) {
        val apps = ChatApp.entries.filter { it.isInstalled(this) }
        MaterialAlertDialogBuilder(this)
            .setTitle("Send to $name with")
            .setItems(apps.map { it.label }.toTypedArray()) { _, which ->
                contacts.add(name, phone, apps[which])
                showContacts()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun initials(name: String): String =
        name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }

    /** Opens the contact's chat in their app with the message ready; the user just taps send. */
    private fun sendTo(contact: FrequentContacts.Contact) {
        val message = text.text.toString().trim()
        if (message.isEmpty()) return
        requestUnlock {
            if (!contact.app.open(this, contact.phone, message)) return@requestUnlock
            contacts.markUsed(contact)
            shareSheetOpen = true
            shared = true
            discardNote()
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
        if (!shareSheetOpen && !shared && !pickingContact && !isFinishing) finishAndRemoveTask()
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
