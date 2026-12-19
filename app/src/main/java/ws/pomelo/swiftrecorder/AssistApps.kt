package ws.pomelo.swiftrecorder

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager

/** Apps where the floating mic button can appear, and how to find their message box. */
object AssistApps {

    /** [entryId]: the message box's view id, when known; otherwise any editable field low on screen. */
    data class App(val label: String, val packageName: String, val entryId: String? = null)

    val catalog = listOf(
        App("WhatsApp", "com.whatsapp", "entry"),
        App("WhatsApp Business", "com.whatsapp.w4b", "entry"),
        App("Telegram", "org.telegram.messenger"),
        App("Signal", "org.thoughtcrime.securesms", "embedded_text_editor"),
        App("Google Messages", "com.google.android.apps.messaging"),
        App("Samsung Messages", "com.samsung.android.messaging"),
        App("Messenger", "com.facebook.orca"),
        App("Instagram", "com.instagram.android"),
        App("Gmail", "com.google.android.gm"),
        App("Slack", "com.Slack"),
        App("Microsoft Teams", "com.microsoft.teams"),
        App("Discord", "com.discord"),
    )

    private const val PREFS = "assist_apps"
    private const val KEY = "enabled"
    private val DEFAULT = setOf("com.whatsapp", "com.whatsapp.w4b")

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Set<String> = prefs(context).getStringSet(KEY, DEFAULT) ?: DEFAULT

    fun setEnabled(context: Context, packageName: String, on: Boolean) {
        val set = enabled(context).toMutableSet()
        if (on) set += packageName else set -= packageName
        prefs(context).edit().putStringSet(KEY, set).apply()
    }

    fun installed(context: Context): List<App> = catalog.filter {
        try {
            context.packageManager.getPackageInfo(it.packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun find(packageName: String) = catalog.find { it.packageName == packageName }
}
