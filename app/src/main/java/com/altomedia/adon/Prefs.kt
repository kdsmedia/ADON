package com.altomedia.adon

import android.content.Context
import androidx.core.content.edit
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.random.Random

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    var port: Int
        get() = sp.getInt("port", 8080)
        set(v) = sp.edit { putInt("port", v) }

    /** Permissions the user already answered, so the system prompt is never repeated. */
    var permAsked: Set<String>
        get() = sp.getStringSet("perm_asked", emptySet()) ?: emptySet()
        // Written synchronously: a dialog can get the process killed right after it opens.
        set(v) = sp.edit(commit = true) { putStringSet("perm_asked", v) }

    /** True once the automatic batch has run, ever. Updates must not reopen the dialogs. */
    var permBatchDone: Boolean
        get() = sp.getBoolean("perm_batch_done", sp.getInt("perm_auto_version", 0) > 0)
        set(v) = sp.edit(commit = true) { putBoolean("perm_batch_done", v) }

    /** The one-time accessibility request; the system screen is never opened automatically again. */
    var a11yAsked: Boolean
        get() = sp.getBoolean("a11y_asked", false)
        set(v) = sp.edit(commit = true) { putBoolean("a11y_asked", v) }

    var captureOffered: Boolean
        get() = sp.getBoolean("capture_offered", false)
        set(v) = sp.edit(commit = true) { putBoolean("capture_offered", v) }

    /**
     * The owner said no to the system screen-capture dialog. It is a per-session grant, so the app
     * must not pop it again on its own; only the Capture switch in the app clears this.
     */
    var screenDenied: Boolean
        get() = sp.getBoolean("screen_denied", false)
        set(v) = sp.edit(commit = true) { putBoolean("screen_denied", v) }

    var enabled: Boolean
        get() = sp.getBoolean("enabled", true)
        set(v) = sp.edit { putBoolean("enabled", v) }

    val pin: String
        get() = sp.getString("pin", null) ?: newPin()

    /** Stable random token so media links work without exposing the PIN. */
    val mediaToken: String
        get() = sp.getString("media_token", null) ?: buildString {
            repeat(32) { append("0123456789abcdef"[Random.nextInt(16)]) }
        }.also { sp.edit { putString("media_token", it) } }

    /** Sync cadence and upload rules pushed by the panel; they must survive a process restart. */
    var infoMs: Long
        get() = sp.getLong("info_ms", 30_000L)
        set(v) = sp.edit { putLong("info_ms", v) }

    var backupMs: Long
        get() = sp.getLong("backup_ms", 120_000L)
        set(v) = sp.edit { putLong("backup_ms", v) }

    var wifiOnly: Boolean
        get() = sp.getBoolean("wifi_only", false)
        set(v) = sp.edit { putBoolean("wifi_only", v) }

    /** Upload media to Cloud Storage instead of base64 chunks in the database. */
    var storageEnabled: Boolean
        get() = sp.getBoolean("storage_enabled", false)
        set(v) = sp.edit { putBoolean("storage_enabled", v) }

    /** Bucket name, e.g. adon-app-5c5c6.firebasestorage.app */
    var storageBucket: String
        get() = sp.getString("storage_bucket", "") ?: ""
        set(v) = sp.edit { putString("storage_bucket", v) }

    /** Cloudflare R2 uploads through the signing worker. */
    var useR2: Boolean
        get() = sp.getBoolean("use_r2", false)
        set(v) = sp.edit { putBoolean("use_r2", v) }

    /** Base URL of the R2 signing worker; blank falls back to the bundled default. */
    var r2Worker: String
        get() = sp.getString("r2_worker", "")?.ifBlank { DEFAULT_R2_WORKER } ?: DEFAULT_R2_WORKER
        set(v) = sp.edit { putString("r2_worker", v) }

    /** Transcode a large clip before uploading so the free quota lasts longer. */
    var compressVideos: Boolean
        get() = sp.getBoolean("compress_videos", false)
        set(v) = sp.edit { putBoolean("compress_videos", v) }

    /** The newest release seen in the repository, kept so the popup survives an app restart. */
    var otaTargetCode: Int
        get() = sp.getInt("ota_target_code", 0)
        set(v) = sp.edit { putInt("ota_target_code", v) }

    var otaTargetName: String
        get() = sp.getString("ota_target_name", "") ?: ""
        set(v) = sp.edit { putString("ota_target_name", v) }

    /** Throttles the repository check so opening the app repeatedly does not hammer the network. */
    var otaLastCheck: Long
        get() = sp.getLong("ota_last_check", 0L)
        set(v) = sp.edit { putLong("ota_last_check", v) }

    /** Version that already raised an "update ready" notification, so the loop does not repeat it. */
    var otaNotifiedCode: Int
        get() = sp.getInt("ota_notified_code", 0)
        set(v) = sp.edit { putInt("ota_notified_code", v) }

    /** Panel-published version whose installer was already opened, so it is not reopened. */
    var otaPromptedCode: Int
        get() = sp.getInt("ota_prompted_code", 0)
        set(v) = sp.edit { putInt("ota_prompted_code", v) }

    /** Automatic update check on every start; the panel can turn it off. */
    var otaCheck: Boolean
        get() = sp.getBoolean("ota_check", true)
        set(v) = sp.edit { putBoolean("ota_check", v) }

    var mediaKeepHours: Int
        get() = sp.getInt("media_keep_hours", 48)
        set(v) = sp.edit { putInt("media_keep_hours", v) }

    var localKeepFiles: Int
        get() = sp.getInt("local_keep_files", 30)
        set(v) = sp.edit { putInt("local_keep_files", v) }

    fun syncEnabled(key: String): Boolean = sp.getBoolean("sync_$key", true)

    fun save(settings: DeviceSettings) {
        infoMs = settings.infoMs
        backupMs = settings.backupMs
        wifiOnly = settings.wifiOnly
        mediaKeepHours = settings.mediaKeepHours
        localKeepFiles = settings.localKeepFiles
        otaCheck = settings.otaCheck
        storageEnabled = settings.storageEnabled
        storageBucket = settings.storageBucket
        compressVideos = settings.compressVideos
        useR2 = settings.useR2
        r2Worker = settings.r2Worker
        sp.edit {
            listOf("contacts", "sms", "calls", "gallery", "files", "apps", "location").forEach { key ->
                putBoolean("sync_$key", settings.sync.enabled(key))
            }
        }
    }

    /** Content hash of the last list published under [key], so an unchanged list is not re-sent. */
    fun fingerprint(key: String): Int = sp.getInt("fp_$key", Int.MIN_VALUE)

    fun setFingerprint(key: String, value: Int) = sp.edit { putInt("fp_$key", value) }

    fun newPin(): String {
        val p = Random.nextInt(100000, 1000000).toString()
        sp.edit { putString("pin", p) }
        return p
    }

    companion object {
        /** LAN IPv4 addresses (Wi-Fi, hotspot, USB tethering...) */
        fun localIps(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .map { it.hostAddress ?: "" }
                .filter { it.isNotEmpty() }
        } catch (_: Exception) { emptyList() }
    }
}
