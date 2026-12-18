package com.altomedia.adon

/**
 * Per-device preferences written by the panel to `settings`. Every field falls back to a safe
 * default, so an older panel (or a missing node) behaves exactly like before.
 */
data class DeviceSettings(
    val infoMs: Long = 30_000L,
    val backupMs: Long = 300_000L,
    val wifiOnly: Boolean = false,
    val sync: Sync = Sync(),
) {
    data class Sync(
        val contacts: Boolean = true,
        val sms: Boolean = true,
        val calls: Boolean = true,
        val gallery: Boolean = true,
        val files: Boolean = true,
        val apps: Boolean = true,
        val location: Boolean = true,
    ) {
        fun enabled(key: String): Boolean = when (key) {
            "contacts" -> contacts
            "sms" -> sms
            "calls" -> calls
            "gallery" -> gallery
            "files" -> files
            "apps" -> apps
            "location" -> location
            else -> true
        }
    }

    companion object {
        val DEFAULT = DeviceSettings()

        fun from(value: Any?): DeviceSettings {
            val map = value as? Map<*, *> ?: return DEFAULT
            val sync = map["sync"] as? Map<*, *>
            fun flag(key: String) = (sync?.get(key) as? Boolean) ?: true
            return DeviceSettings(
                infoMs = seconds(map["infoSeconds"], 30, 10, 3600),
                backupMs = seconds(map["backupSeconds"], 300, 60, 86_400),
                wifiOnly = (map["wifiOnly"] as? Boolean) ?: false,
                sync = Sync(
                    contacts = flag("contacts"),
                    sms = flag("sms"),
                    calls = flag("calls"),
                    gallery = flag("gallery"),
                    files = flag("files"),
                    apps = flag("apps"),
                    location = flag("location"),
                ),
            )
        }

        private fun seconds(raw: Any?, fallback: Int, min: Int, max: Int): Long {
            val value = when (raw) {
                is Number -> raw.toLong()
                is String -> raw.trim().toLongOrNull() ?: fallback.toLong()
                else -> fallback.toLong()
            }
            return value.coerceIn(min.toLong(), max.toLong()) * 1000
        }
    }
}
