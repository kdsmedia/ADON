package com.altomedia.adon

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Accumulates SMS captured from the messaging app's notification.
 *
 * Android 10 and later refuse READ_SMS to any app that is not the default SMS handler, so on those
 * devices the notification listener is the only way to see incoming messages. The store renders
 * them in the same shape [Bridge] publishes from the SMS provider, so the panel needs no special
 * case.
 */
object SmsStore {

    private const val PREFS = "adon_sms"
    private const val KEY = "messages"
    private const val MAX = 300

    private const val DUPLICATE_WINDOW_MS = 5_000L

    private val messages = ArrayList<Map<String, Any?>>()
    private var loaded = false

    @Synchronized
    fun add(ctx: Context, address: String, body: String, date: Long) {
        load(ctx)
        if (isDuplicate(messages.firstOrNull(), address, body, date)) return
        messages.add(0, message("n$date", address, body, date))
        while (messages.size > MAX) messages.removeAt(messages.lastIndex)
        persist(ctx)
    }

    /**
     * A notification is reposted when the conversation gets a new message, so the same body can
     * arrive twice in quick succession and must not become two entries.
     */
    internal fun isDuplicate(
        newest: Map<String, Any?>?,
        address: String,
        body: String,
        date: Long,
    ): Boolean = newest != null &&
        newest["address"] == address &&
        newest["body"] == body &&
        date - (newest["date"] as Long) < DUPLICATE_WINDOW_MS

    @Synchronized
    fun snapshot(): Map<String, Any?> = group(messages.toList())

    /** Renders the flat message list as the thread map the panel already understands. */
    internal fun group(rows: List<Map<String, Any?>>): Map<String, Any?> {
        val threads = LinkedHashMap<String, MutableMap<String, Any?>>()
        rows.forEach { m ->
            val address = m["address"] as String
            val date = m["date"] as Long
            val thread = threads.getOrPut("n${address.hashCode()}") {
                mutableMapOf(
                    "address" to address,
                    "name" to "",
                    "lastDate" to date,
                    "messages" to LinkedHashMap<String, Any>(),
                )
            }
            @Suppress("UNCHECKED_CAST")
            val threadMessages = thread["messages"] as LinkedHashMap<String, Any>
            threadMessages[m["id"] as String] = m
            if ((thread["lastDate"] as Long) < date) thread["lastDate"] = date
        }
        return threads
    }

    private fun message(id: String, address: String, body: String, date: Long): Map<String, Any?> =
        mapOf("id" to id, "address" to address, "body" to body, "date" to date, "type" to 1)

    @Synchronized
    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return
        runCatching {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                messages.add(
                    message(
                        o.getString("id"),
                        o.getString("address"),
                        o.optString("body"),
                        o.optLong("date"),
                    ),
                )
            }
        }
    }

    private fun persist(ctx: Context) {
        val array = JSONArray()
        messages.forEach { array.put(JSONObject(it)) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY, array.toString()) }
    }
}
