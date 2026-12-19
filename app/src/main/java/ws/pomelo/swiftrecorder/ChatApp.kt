package ws.pomelo.swiftrecorder

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.core.content.getSystemService

/** Apps that can open one person's chat (by phone number) with the message ready. */
enum class ChatApp(val label: String, val packageName: String?, @DrawableRes val badge: Int, val color: Int) {
    WHATSAPP("WhatsApp", "com.whatsapp", R.drawable.ic_chat, Color.parseColor("#25D366")),
    WHATSAPP_BUSINESS("WhatsApp Business", "com.whatsapp.w4b", R.drawable.ic_chat, Color.parseColor("#128C7E")),
    SMS("SMS", null, R.drawable.ic_sms, Color.parseColor("#1A73E8")),
    TELEGRAM("Telegram", "org.telegram.messenger", R.drawable.ic_send, Color.parseColor("#2AABEE"));

    fun isInstalled(context: Context): Boolean {
        val pkg = packageName ?: return true
        return try {
            context.packageManager.getPackageInfo(pkg, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    /** Opens the chat with [phone] (digits with country code). Returns false if it couldn't. */
    fun open(context: Context, phone: String, message: String): Boolean {
        val intent = when (this) {
            WHATSAPP, WHATSAPP_BUSINESS -> Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://api.whatsapp.com/send?phone=$phone&text=${Uri.encode(message)}")
            ).setPackage(packageName)
            SMS -> Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:+$phone")).putExtra("sms_body", message)
            TELEGRAM -> {
                // Telegram can't prefill text for a phone-number chat: copy it to paste.
                context.getSystemService<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("Message", message))
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(context, "Message copied: paste it in the chat", Toast.LENGTH_LONG).show()
                }
                Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?phone=$phone")).setPackage(packageName)
            }
        }
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "$label is not available", Toast.LENGTH_SHORT).show()
            false
        }
    }

    companion object {
        fun fromName(name: String?) = entries.find { it.name == name } ?: WHATSAPP
    }
}
