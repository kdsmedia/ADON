package com.altomedia.adon

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One admin broadcast, kept so the phone can read it again after the shade entry is gone. */
data class InboxItem(
    val id: String,
    val title: String,
    val message: String,
    val url: String,
    val buttonLabel: String,
    val at: Long,
    val read: Boolean,
)

/**
 * Local inbox for the panel's public notifications.
 *
 * The shade entry is enough for a glance, but a broadcast that arrives while the phone is locked is
 * easily missed, so every message is also written here. The list is capped so storage cannot grow
 * without bound, and it never leaves the device.
 */
class NotificationStore(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("adon_inbox", Context.MODE_PRIVATE)

    companion object {
        const val MAX = 100
        /** Local broadcast so an open activity can refresh its badge without polling. */
        const val ACTION_ADDED = "com.altomedia.adon.NOTIF_ADDED"
    }

    fun add(title: String, message: String, url: String, buttonLabel: String): InboxItem {
        val now = System.currentTimeMillis()
        val item = InboxItem(
            id = "$now-${(100..999).random()}",
            title = title,
            message = message,
            url = url,
            buttonLabel = buttonLabel,
            at = now,
            read = false,
        )
        save((listOf(item) + all()).take(MAX))
        return item
    }

    fun all(): List<InboxItem> {
        val raw = sp.getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                InboxItem(
                    id = o.optString("id"),
                    title = o.optString("title", "ADON"),
                    message = o.optString("message"),
                    url = o.optString("url"),
                    buttonLabel = o.optString("buttonLabel"),
                    at = o.optLong("at"),
                    read = o.optBoolean("read"),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun unreadCount(): Int = all().count { !it.read }

    fun markAllRead() {
        val items = all()
        if (items.none { !it.read }) return
        save(items.map { it.copy(read = true) })
    }

    fun delete(id: String) = save(all().filterNot { it.id == id })

    fun clear() = save(emptyList())

    private fun save(items: List<InboxItem>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("title", item.title)
                    .put("message", item.message)
                    .put("url", item.url)
                    .put("buttonLabel", item.buttonLabel)
                    .put("at", item.at)
                    .put("read", item.read)
            )
        }
        sp.edit().putString(KEY, arr.toString()).apply()
    }
}

private const val KEY = "items"
