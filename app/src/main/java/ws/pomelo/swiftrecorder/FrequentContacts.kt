package ws.pomelo.swiftrecorder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Contacts added on the share screen, each with the app to reach them, most used first. */
class FrequentContacts(context: Context) {

    data class Contact(val name: String, val phone: String, val app: ChatApp, val uses: Int, val lastUsed: Long) {
        fun sameAs(other: Contact) = phone == other.phone && app == other.app
    }

    private val prefs = context.getSharedPreferences("frequent_contacts", Context.MODE_PRIVATE)

    fun all(): List<Contact> {
        val json = JSONArray(prefs.getString(KEY, "[]"))
        return (0 until json.length()).map { i ->
            val o = json.getJSONObject(i)
            Contact(
                o.getString("name"), o.getString("phone"), ChatApp.fromName(o.optString("app")),
                o.optInt("uses"), o.optLong("lastUsed")
            )
        }.sortedWith(compareByDescending<Contact> { it.uses }.thenByDescending { it.lastUsed })
    }

    /** Adds the contact for that app, or updates its name if it is already there. */
    fun add(name: String, phone: String, app: ChatApp) {
        val new = Contact(name, phone, app, 0, System.currentTimeMillis())
        val old = all().find { it.sameAs(new) }
        save(all().filterNot { it.sameAs(new) } + (old?.copy(name = name) ?: new))
    }

    fun markUsed(contact: Contact) =
        save(all().map { if (it.sameAs(contact)) it.copy(uses = it.uses + 1, lastUsed = System.currentTimeMillis()) else it })

    fun remove(contact: Contact) = save(all().filterNot { it.sameAs(contact) })

    private fun save(list: List<Contact>) {
        val json = JSONArray()
        list.forEach {
            json.put(JSONObject().put("name", it.name).put("phone", it.phone).put("app", it.app.name).put("uses", it.uses).put("lastUsed", it.lastUsed))
        }
        prefs.edit().putString(KEY, json.toString()).apply()
    }

    companion object {
        private const val KEY = "contacts"

        /**
         * International number as WhatsApp wants it: digits only, with country code.
         * Numbers saved without one are taken as Spanish (+34).
         */
        fun normalize(raw: String): String? {
            val trimmed = raw.trim()
            var digits = trimmed.filter(Char::isDigit)
            when {
                trimmed.startsWith("+") -> Unit
                digits.startsWith("00") -> digits = digits.drop(2)
                digits.length == 9 -> digits = "34$digits"
            }
            return digits.takeIf { it.length >= 8 }
        }
    }
}
