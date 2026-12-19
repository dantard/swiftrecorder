package ws.pomelo.swiftrecorder

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Rect
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.core.content.getSystemService
import kotlin.math.abs

/**
 * Floating mic button over open chats in the apps chosen in Settings ([AssistApps]; WhatsApp by
 * default). Class name kept from when it was WhatsApp only, so it stays enabled in Accessibility. Tapping it opens
 * [QuickRecordActivity]; the transcript it returns is typed into the chat's message box (or
 * copied, if the box isn't found).
 */
class WhatsAppAssistService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager
    private var bubble: View? = null
    private lateinit var params: WindowManager.LayoutParams
    private var pendingText: String? = null
    private val entryBounds = Rect() // the message box, last seen
    private var currentPackage = "" // app the button is showing in: each app keeps its own position
    private var dragging = false
    private var insertAttempts = 0

    private val checkChat = Runnable { updateBubble() }

    // Apps chosen in Settings: only those are observed.
    private val appsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> applyPackages() }

    private fun applyPackages() {
        serviceInfo = serviceInfo?.apply { packageNames = AssistApps.enabled(this@WhatsAppAssistService).toTypedArray() }
        updateBubble()
    }

    // While the button shows, keep checking: leaving WhatsApp sends us no event.
    private val poll = object : Runnable {
        override fun run() {
            updateBubble()
            if (bubble?.visibility == View.VISIBLE) handler.postDelayed(this, POLL_MS)
        }
    }

    private val insert = object : Runnable {
        override fun run() {
            val text = pendingText ?: return
            val entry = findEntry()
            if (entry != null && setEntryText(entry, text)) {
                pendingText = null
                return
            }
            if (++insertAttempts < 16) {
                handler.postDelayed(this, 250)
            } else {
                pendingText = null
                getSystemService<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("Message", text))
                Toast.makeText(this@WhatsAppAssistService, "Message copied: paste it in the chat", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onServiceConnected() {
        instance = this
        windowManager = getSystemService()!!
        createBubble()
        AssistApps.prefs(this).registerOnSharedPreferenceChangeListener(appsListener)
        applyPackages()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        handler.removeCallbacks(checkChat)
        handler.postDelayed(checkChat, 120)
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        instance = null
        AssistApps.prefs(this).unregisterOnSharedPreferenceChangeListener(appsListener)
        handler.removeCallbacksAndMessages(null)
        bubble?.let { windowManager.removeView(it) }
        bubble = null
        super.onDestroy()
    }

    private fun findEntry(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString() ?: return null
        if (pkg !in AssistApps.enabled(this)) return null
        currentPackage = pkg
        AssistApps.find(pkg)?.entryId?.let { id ->
            root.findAccessibilityNodeInfosByViewId("$pkg:id/$id").firstOrNull()?.let { return it }
        }
        return lowestEditable(root)
    }

    /** A chat's message box: the editable field nearest the bottom, in the lower part of the screen. */
    private fun lowestEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val screenHeight = resources.displayMetrics.heightPixels
        val bounds = Rect()
        var best: AccessibilityNodeInfo? = null
        var bestBottom = (screenHeight * 0.4).toInt()
        val stack = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        while (stack.isNotEmpty() && visited++ < 2000) {
            val node = stack.removeLast()
            if (node.isEditable && node.isVisibleToUser) {
                node.getBoundsInScreen(bounds)
                if (bounds.bottom > bestBottom) {
                    best = node
                    bestBottom = bounds.bottom
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(stack::add)
        }
        return best
    }

    private fun updateBubble() {
        val view = bubble ?: return
        val entry = findEntry()
        val wasVisible = view.visibility == View.VISIBLE
        view.visibility = if (entry != null) View.VISIBLE else View.GONE
        if (entry != null) {
            entry.getBoundsInScreen(entryBounds)
            follow(view)
        }
        if (entry != null && !wasVisible) {
            handler.removeCallbacks(poll)
            handler.postDelayed(poll, POLL_MS)
        }
    }

    /**
     * Places the button: fixed on screen, or at the same height relative to the message box's top
     * (same x on screen), so it moves up and down with it when the keyboard opens or closes.
     * Default for the latter: just above the box, at the right edge.
     */
    private fun follow(view: View) {
        if (dragging) return
        val (w, h) = bubbleSize(view)
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val (screenW, screenH) = screenSize()
        val x: Int
        val y: Int
        if (isFixed(this)) {
            // Fixed on screen. Default: right edge, a little below the middle.
            x = prefs.getInt(key(KEY_FIXED_X), screenW - w - (8 * resources.displayMetrics.density).toInt())
            y = prefs.getInt(key(KEY_FIXED_Y), (screenH * 0.45).toInt())
        } else {
            // Only up and down with the box: its width changes as icons hide while typing.
            x = prefs.getInt(key(KEY_FOLLOW_X), screenW - w - (8 * resources.displayMetrics.density).toInt())
            y = entryBounds.top + prefs.getInt(key(KEY_OFFSET_Y), -h - (12 * resources.displayMetrics.density).toInt())
        }
        val newX = x.coerceIn(0, screenW - w)
        val newY = y.coerceIn(0, screenH - h)
        if (params.x != newX || params.y != newY) {
            params.x = newX
            params.y = newY
            windowManager.updateViewLayout(view, params)
        }
    }

    /** Position keys are per app. */
    private fun key(name: String) = "$name:$currentPackage"

    private fun bubbleSize(view: View): Pair<Int, Int> {
        val fallback = (64 * resources.displayMetrics.density).toInt()
        return (view.width.takeIf { it > 0 } ?: fallback) to (view.height.takeIf { it > 0 } ?: fallback)
    }

    private fun screenSize(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            android.util.DisplayMetrics().also {
                @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealMetrics(it)
            }.let { it.widthPixels to it.heightPixels }
        }

    /** Replaces whatever is in the box (e.g. the previous dictation) with [text]. */
    private fun setEntryText(entry: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!entry.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        entry.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return true
    }

    /** Called by [QuickRecordActivity] with the transcript; WhatsApp is back on top shortly after. */
    fun insertWhenReady(text: String) {
        pendingText = text
        insertAttempts = 0
        handler.removeCallbacks(insert)
        handler.postDelayed(insert, 300)
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun createBubble() {
        val themed = ContextThemeWrapper(this, R.style.Theme_SwiftRecorder)
        val view = LayoutInflater.from(themed).inflate(R.layout.overlay_mic_bubble, null)
        view.visibility = View.GONE
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Screen coordinates, like the message box's bounds.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setFitInsetsTypes(0)
        }

        // Drag anywhere on screen to move it (it then keeps that offset from the message box);
        // a tap opens the recorder.
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y; dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (dragging || abs(dx) > slop || abs(dy) > slop) {
                        dragging = true
                        val (screenW, screenH) = screenSize()
                        params.x = (startX + dx).toInt().coerceIn(0, screenW - v.width)
                        params.y = (startY + dy).toInt().coerceIn(0, screenH - v.height)
                        windowManager.updateViewLayout(v, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        dragging = false
                        val edit = prefs.edit()
                        if (isFixed(this)) edit.putInt(key(KEY_FIXED_X), params.x).putInt(key(KEY_FIXED_Y), params.y)
                        else edit.putInt(key(KEY_FOLLOW_X), params.x).putInt(key(KEY_OFFSET_Y), params.y - entryBounds.top)
                        edit.apply()
                    } else openRecorder()
                }
            }
            true
        }
        windowManager.addView(view, params)
        bubble = view
    }

    private fun openRecorder() {
        bubble?.visibility = View.GONE
        startActivity(
            Intent(this, QuickRecordActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        )
    }

    companion object {
        private const val PREFS = "whatsapp_assist"
        private const val KEY_FOLLOW_X = "follow_x"
        private const val KEY_OFFSET_Y = "offset_from_box_top"
        private const val KEY_FIXED_X = "fixed_x"
        private const val KEY_FIXED_Y = "fixed_y"
        private const val KEY_FIXED = "fixed_on_screen"
        private const val POLL_MS = 150L

        /** Position mode: fixed on screen, or following the message box (default). */
        fun isFixed(context: Context) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_FIXED, false)

        fun setFixed(context: Context, fixed: Boolean) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_FIXED, fixed).apply()

        var instance: WhatsAppAssistService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabled.split(':').any {
                it.equals("${context.packageName}/${WhatsAppAssistService::class.java.name}", ignoreCase = true)
            }
        }
    }
}
