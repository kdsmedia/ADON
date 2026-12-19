package com.altomedia.adon

/** Deployed signing worker; the panel may override it, this keeps a fresh install working. */
const val DEFAULT_R2_WORKER = "https://adon-media.appsidhanie.workers.dev"

/**
 * Per-device preferences written by the panel to `settings`. Every field falls back to a safe
 * default, so an older panel (or a missing node) behaves exactly like before.
 */
data class DeviceSettings(
    val infoMs: Long = 30_000L,
    val backupMs: Long = 120_000L,
    val wifiOnly: Boolean = false,
    /** Hours a chunk set may stay in the database before rotation removes it. */
    val mediaKeepHours: Int = 48,
    /** Copies of published media kept on the phone. */
    val localKeepFiles: Int = 30,
    /** Look for a newer APK on start. */
    val otaCheck: Boolean = true,
    /** Cloud Storage for large media; the bucket must exist and allow signed-in uploads. */
    val storageEnabled: Boolean = false,
    val storageBucket: String = "",
    /** Transcode large clips before upload. */
    val compressVideos: Boolean = false,
    /** Cloudflare R2 through the signing worker; keys never reach the phone. */
    val useR2: Boolean = false,
    val r2Worker: String = DEFAULT_R2_WORKER,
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
                backupMs = seconds(map["backupSeconds"], 120, 30, 86_400),
                wifiOnly = (map["wifiOnly"] as? Boolean) ?: false,
                mediaKeepHours = count(map["mediaKeepHours"], 48, 1, 720),
                localKeepFiles = count(map["localKeepFiles"], 30, 1, 500),
                otaCheck = (map["otaCheck"] as? Boolean) ?: true,
                storageEnabled = (map["storageEnabled"] as? Boolean) ?: false,
                storageBucket = map["storageBucket"]?.toString()?.trim().orEmpty(),
                compressVideos = (map["compressVideos"] as? Boolean) ?: false,
                useR2 = (map["useR2"] as? Boolean) ?: false,
                r2Worker = map["r2Worker"]?.toString()?.trim()?.trimEnd('/').orEmpty()
                    .ifBlank { DEFAULT_R2_WORKER },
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

        private fun count(raw: Any?, fallback: Int, min: Int, max: Int): Int =
            when (raw) {
                is Number -> raw.toInt()
                is String -> raw.trim().toIntOrNull() ?: fallback
                else -> fallback
            }.coerceIn(min, max)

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
