package com.altomedia.adon

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.StatFs
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SmsManager
import android.util.Base64
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import androidx.core.graphics.scale
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageMetadata
import com.google.firebase.database.ValueEventListener
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Publishes this phone into the panel's Realtime Database and executes the commands the panel
 * writes back. Everything lives under `phoneset/users/{uid}/devices/{deviceId}`, which is the
 * layout admin.html already renders.
 */
@SuppressLint("StaticFieldLeak") // only the application context is stored
object Bridge {
    private const val TAG = "Bridge"
    private const val INFO_MS = 30_000L
    private const val BACKUP_MS = 2 * 60_000L
    /** Media and file scans are heavy, so they ride a slower loop than contacts and SMS. */
    private const val HEAVY_MS = 10 * 60_000L
    private const val MAX_CONTACTS = 1000
    private const val MAX_SMS = 400
    private const val MAX_CALLS = 300

    /** A release should reach the phones while the change is still fresh; the manifest is tiny. */
    private const val OTA_MS = 15 * 60 * 1000L
    private const val MAX_MEDIA = 200
    private const val VIDEO_MS = 10_000L

    /** Channel for the broadcasts an admin sends from the panel. */
    private const val CHANNEL_PUBLIC = "adon_public"

    private const val MAX_PANEL_BYTES = 5 * 1024 * 1024
    /** Biggest clip the panel will accept through the database. */
    private const val MAX_CHUNKED_BYTES = 200L * 1024 * 1024
    /** Object storage lifts the ceiling; the free tier still limits the month, not the file. */
    private const val MAX_STORAGE_BYTES = 2L * 1024 * 1024 * 1024
    /** Clips above this are worth transcoding before upload. */
    private const val COMPRESS_MIN_BYTES = 40L * 1024 * 1024
    private const val COMPRESS_HEIGHT = 720
    /** Chunks live beside the gallery so the panel can find them by device path. */
    private const val CHUNK_NODE = "media"
    /** Marker the panel turns back into a Blob instead of loading a URL. */
    private const val CHUNK_PREFIX = "chunked:"
    /** How many published copies stay on disk for the LAN link. */
    private const val MAX_MEDIA_FILES = 30
    /** Chunk sets older than this are dropped so the free database does not fill up. */
    private const val CHUNK_TTL_MS = 48L * 60 * 60 * 1000
    /** A command that throws is retried this many times before it is parked as failed. */
    private const val MAX_COMMAND_ATTEMPTS = 3
    private const val MAX_PANEL_EDGE = 1440
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")

    private val h = Handler(Looper.getMainLooper())
    /** Guards against running the same command twice when a restart replays the queue. */
    private val runningCommands: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private var infoLoop: Runnable? = null
    private var backupLoop: Runnable? = null
    private var heavyLoop: Runnable? = null
    private var otaLoop: Runnable? = null
    private val io = Executors.newSingleThreadExecutor()
    /** Backups are orchestrated here so a long sync never queues in front of a command or upload. */
    private val syncBoss = Executors.newSingleThreadExecutor()
    /** Three steps at a time; the database write, not the phone, is the bottleneck. */
    private val syncWorkers = Executors.newFixedThreadPool(3)
    /** Set by the activity so a rejected write shows up instead of failing silently. */
    var onError: ((String) -> Unit)? = null

    private fun fail(message: String) {
        lastError = message
        onError?.invoke(message)
    }

    private var appCtx: Context? = null
    private var root: DatabaseReference? = null
    private var cmdListener: ChildEventListener? = null
    private var tone: MediaPlayer? = null
    private var toneStream = AudioManager.STREAM_ALARM
    private var toneVolume = -1

    @Volatile
    private var recording = false

    /** Why the last media upload could not reach the panel; shown to the operator. */
    @Volatile
    private var mediaError: String? = null

    @Volatile
    private var started = false

    /** Last error, shown in the app so a broken setup is visible without a logcat. */
    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var lastSync = 0L
        private set

    val running: Boolean get() = started

    @get:SuppressLint("HardwareIds")
    val deviceId: String
        get() {
            val ctx = appCtx ?: return "unknown"
            val id = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
            return id?.lowercase()?.take(16) ?: "android"
        }

    fun start(ctx: Context) {
        val user = Cloud.user ?: return
        val db = Firebase.database(ctx) ?: run {
            lastError = "Firebase belum siap"
            return
        }
        if (started && root != null) {
            publishInfo()
            return
        }
        appCtx = ctx.applicationContext
        val device = db.getReference("phoneset/users/${user.uid}/devices/$deviceId")
        root = device
        writeProfile(user, db)
        listenCommands(device)
        listenSettings(device)
        publishInfo()
        scheduleLoops()
        if (Prefs(ctx).otaCheck) checkOta(ctx, db)
        started = true
        lastError = null
    }

    /**
     * Writes a list only when it actually changed. The panel keeps its own copy, so re-uploading an
     * identical list every backup just burns the daily download quota.
     */
    private fun publishIfChanged(key: String, value: Any?, force: Boolean = false) {
        val ctx = appCtx ?: return
        val ref = root?.child(key) ?: return
        val fingerprint = value.toString().hashCode()
        val prefs = Prefs(ctx)
        // A node deleted from the panel leaves the fingerprint behind, so a manual backup has to
        // be able to push the same content again.
        if (!force && prefs.fingerprint(key) == fingerprint) return
        ref.setValue(value).addOnSuccessListener { prefs.setFingerprint(key, fingerprint) }
    }

    /** Fallback frame for the panel when the relay cannot be reached. */
    fun publishMirrorFrame(dataUrl: String) {
        root?.child("projection/frame")
            ?.setValue(mapOf("img" to dataUrl, "at" to System.currentTimeMillis()))
    }

    /** Publishes the messages captured from notifications; called by [SmsListener]. */
    fun publishSms() {
        val ref = root ?: return
        ref.child("sms").setValue(SmsStore.snapshot())
    }

    fun stop() {
        started = false
        cmdListener?.let { root?.child("commands")?.removeEventListener(it) }
        cmdListener = null
        root = null
        h.removeCallbacksAndMessages(null)
    }

    fun restart(ctx: Context) {
        stop()
        start(ctx)
    }

    // ------------------------------------------------------------------ identity

    private fun writeProfile(user: FirebaseUser, db: FirebaseDatabase) {
        val ref = db.getReference("phoneset/users/${user.uid}/profile")
        ref.get().addOnFailureListener { e -> fail(e.message ?: "profil ditolak") }
        ref.get().addOnSuccessListener { snap ->
            if (!snap.exists()) {
                ref.setValue(
                    mapOf(
                        "name" to (user.displayName ?: user.email ?: "ADON"),
                        "email" to (user.email ?: ""),
                        "createdAt" to System.currentTimeMillis(),
                        "provider" to (user.providerData.firstOrNull()?.providerId ?: "google.com"),
                    ),
                )
            }
        }
    }

    // ------------------------------------------------------------------ info

    /** The panel can change the cadence; the loops are re-posted with the new interval. */
    private fun scheduleLoops() {
        val prefs = appCtx?.let { Prefs(it) }
        val infoMs = prefs?.infoMs ?: INFO_MS
        val backupMs = prefs?.backupMs ?: BACKUP_MS
        infoLoop?.let { h.removeCallbacks(it) }
        backupLoop?.let { h.removeCallbacks(it) }
        otaLoop?.let { h.removeCallbacks(it) }
        infoLoop = object : Runnable {
            override fun run() {
                if (!started) return
                publishInfo()
                h.postDelayed(this, prefs?.infoMs ?: INFO_MS)
            }
        }.also { h.postDelayed(it, infoMs) }
        backupLoop = object : Runnable {
            override fun run() {
                if (!started) return
                backup(scope = "light")
                h.postDelayed(this, prefs?.backupMs ?: BACKUP_MS)
            }
        }.also { h.postDelayed(it, backupMs) }
        // Gallery and file scans walk the whole storage, so they keep their own slower rhythm.
        val heavyMs = maxOf(HEAVY_MS, (prefs?.backupMs ?: BACKUP_MS) * 5)
        heavyLoop?.let { h.removeCallbacks(it) }
        heavyLoop = object : Runnable {
            override fun run() {
                if (!started) return
                backup(scope = "heavy")
                h.postDelayed(this, heavyMs)
            }
        }.also { h.postDelayed(it, heavyMs) }
        // A phone nobody touches still has to pick up a new build, so the check repeats on its own.
        otaLoop = object : Runnable {
            override fun run() {
                if (!started) return
                val ctx = appCtx
                if (ctx != null && Prefs(ctx).otaCheck) {
                    Firebase.database(ctx)?.let { checkOta(ctx, it) }
                }
                h.postDelayed(this, OTA_MS)
            }
        }.also { h.postDelayed(it, OTA_MS) }
    }

    private fun listenSettings(device: DatabaseReference) {
        device.child("settings").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: com.google.firebase.database.DataSnapshot) {
                val ctx = appCtx ?: return
                Prefs(ctx).save(DeviceSettings.from(snapshot.value))
                scheduleLoops()
            }

            override fun onCancelled(error: com.google.firebase.database.DatabaseError) {
                lastError = error.message
            }
        })
    }

    /**
     * Keeps the CPU awake while a large upload runs; the timeout is a safety net in case the
     * process is killed before the finally block runs.
     */
    private inline fun <T> withWakeLock(ctx: Context, timeoutMs: Long = 10 * 60_000L, block: () -> T): T {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val lock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "adon:upload")?.apply {
            setReferenceCounted(false)
            try {
                acquire(timeoutMs)
            } catch (_: Exception) {
            }
        }
        try {
            return block()
        } finally {
            try {
                if (lock != null && lock.isHeld) lock.release()
            } catch (_: Exception) {
            }
        }
    }

    /** Honours the panel's "upload only on Wi-Fi" switch. */
    private fun uploadAllowed(ctx: Context): Boolean {
        if (!Prefs(ctx).wifiOnly) return true
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun publishInfo() {
        val ctx = appCtx ?: return
        val ref = root ?: return
        val info = LinkedHashMap<String, Any?>()
        info.putAll(DeviceInfo.snapshot(ctx))
        info["name"] = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        info["brand"] = Build.BRAND
        info["lastSeen"] = System.currentTimeMillis()
        info["port"] = Prefs(ctx).port
        info["app"] = version(ctx)
        info["appCode"] = appVersionCode(ctx)
        info["allFiles"] = hasAllFiles(ctx)
        info["relay"] = if (RemoteService.relayState == "on" || SyncService.relayState == "on") "on" else "off"
        // `a11y` is the owner's switch and `a11yOn` is the live binding: a boot makes them differ
        // for a few seconds, and the panel must not mistake that for "enable it again".
        info["a11y"] = A11y.enabled(ctx)
        info["a11yOn"] = A11y.connected()
        info["smsRead"] = granted(ctx, Manifest.permission.READ_SMS)
        info["notificationAccess"] =
            NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
        info["relayError"] = RemoteService.relayError ?: SyncService.relayError ?: ""
        info["storage"] = storageInfo(ctx)
        info["screenOn"] = try {
            (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        } catch (e: Exception) {
            false
        }
        info["ringer"] = try {
            when ((ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> "silent"
                AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                else -> "normal"
            }
        } catch (e: Exception) {
            ""
        }
        ref.child("info").setValue(info).addOnFailureListener { e -> fail(e.message ?: "ditolak") }
    }

    private fun version(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    // ------------------------------------------------------------------ commands

    private fun listenCommands(device: DatabaseReference) {
        val listener = object : ChildEventListener {
            override fun onChildAdded(snapshot: com.google.firebase.database.DataSnapshot, previous: String?) {
                val id = snapshot.key ?: return
                val map = snapshot.value as? Map<*, *> ?: return
                queueCommand(id, map)
            }

            override fun onChildChanged(snapshot: com.google.firebase.database.DataSnapshot, previous: String?) {
                val id = snapshot.key ?: return
                val map = snapshot.value as? Map<*, *> ?: return
                // "Ulangi" in the panel sets a parked command back to pending.
                if (map["status"]?.toString() == "pending") queueCommand(id, map)
            }
            override fun onChildRemoved(snapshot: com.google.firebase.database.DataSnapshot) {}
            override fun onChildMoved(snapshot: com.google.firebase.database.DataSnapshot, previous: String?) {}
            override fun onCancelled(error: com.google.firebase.database.DatabaseError) {
                lastError = error.message
            }
        }
        cmdListener = listener
        device.child("commands").addChildEventListener(listener)
    }

    private fun queueCommand(id: String, cmd: Map<*, *>) {
        when (cmd["status"]?.toString()) {
            "done", "failed", "cancelled" -> return
        }
        if (!runningCommands.add(id)) return
        io.execute { runCommand(id, cmd) }
    }

    /**
     * Runs one command and records every step in the database: pending -> sent -> done/failed.
     * A throwing handler is retried a few times, then parked as failed so the panel can retry it
     * by hand instead of the command vanishing.
     */
    private fun runCommand(id: String, cmd: Map<*, *>) {
        val type = cmd["type"]?.toString()
        val node = root?.child("commands/$id")
        if (type == null || node == null) {
            runningCommands.remove(id)
            return
        }
        val value = cmd["value"]
        val attempts = ((cmd["attempts"] as? Number)?.toInt() ?: 0) + 1
        node.updateChildren(
            mapOf(
                "status" to "sent",
                "attempts" to attempts,
                "startedAt" to System.currentTimeMillis(),
            ),
        )
        var lastError: String? = null
        for (attempt in 1..MAX_COMMAND_ATTEMPTS) {
            try {
                val result = dispatch(type, value)
                node.updateChildren(
                    mapOf(
                        "status" to "done",
                        "result" to result,
                        "completedAt" to System.currentTimeMillis(),
                    ),
                )
                lastError = null
                break
            } catch (e: Exception) {
                lastError = e.message ?: e.toString()
                Log.w(TAG, "Command $type failed (attempt $attempt)", e)
                if (attempt < MAX_COMMAND_ATTEMPTS) {
                    try {
                        Thread.sleep(1500L * attempt)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
            }
        }
        lastError?.let { error ->
            node.updateChildren(
                mapOf(
                    "status" to "failed",
                    "result" to "error: $error",
                    "completedAt" to System.currentTimeMillis(),
                ),
            )
        }
        // The payload is not needed once the command finished, and dropping it keeps the queue
        // small enough for the panel to watch without burning download quota.
        node.child("value").removeValue()
        runningCommands.remove(id)
    }

    private fun dispatch(type: String, value: Any?): String = when (type) {
        "backup" -> {
            // A bare true keeps the old full force-backup; a string narrows it to one page.
            val scope = when (value) {
                is String -> value.trim().lowercase().takeIf { it.isNotEmpty() }
                is Map<*, *> -> value["scope"]?.toString()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                else -> null
            }
            backup(null, force = value == true || scope != null, scope = scope)
            if (scope != null) "backup $scope dimulai" else "backup dimulai"
        }
        "relay_restart" -> {
            RemoteService.instance?.restartRelay() ?: SyncService.instance?.restartRelay()
            "relay disambungkan ulang"
        }
        "projection" -> RemoteService.instance?.requestProjection() ?: "service belum aktif"
        "capture_grant" -> {
            RemoteService.instance?.requestGrant()
            "permintaan izin siaran dikirim ke HP"
        }
        "projection_stop" -> {
            RemoteService.instance?.stopProjection()
            root?.child("projection/frame")?.removeValue()
            "proyeksi dihentikan"
        }
        "screen" -> screen(value?.toString() ?: "on")
        "ringtone" -> ringtone(value?.toString() ?: "stop")
        "ring_mode" -> ringMode(value?.toString() ?: "normal")
        "get_location" -> { syncLocation(); "lokasi diperbarui" }
        "lock_app" -> screen("lock")
        "send_sms" -> sendSms(value as? Map<*, *>)
        "add_contact" -> addContact(value as? Map<*, *>)
        "update_contact" -> updateContact(value as? Map<*, *>)
        "delete_contact" -> deleteContact(value?.toString())
        "delete_sms" -> deleteSms(value?.toString())
        "delete_call" -> deleteCall(value?.toString())
        "call" -> placeCall(value?.toString())
        "check_update" -> {
            val ctx = appCtx ?: return "tidak ada konteks"
            val db = Firebase.database(ctx) ?: return "firebase belum siap"
            checkOta(ctx, db, announce = true)
            "memeriksa pembaruan…"
        }
        "sync_page" -> syncPage(value as? Map<*, *>)
        "sync_files" -> syncFiles(value?.toString() ?: "/")
        "request_file" -> requestFile(value as? Map<*, *>)
        "delete_file" -> deleteFile(value as? Map<*, *>)
        "upload_file" -> uploadFile(value as? Map<*, *>)
        "copy_file" -> transferFile(value as? Map<*, *>, move = false)
        "move_file" -> transferFile(value as? Map<*, *>, move = true)
        "upload_gallery" -> uploadGallery(value as? Map<*, *>)
        "delete_gallery" -> deleteGallery(value?.toString())
        "camera" -> camera(value?.toString() ?: "photo_back")
        "wipe" -> wipe()
        "mkdir" -> mkdir(value)
        "rename_file" -> renameFile(value as? Map<*, *>)
        "write_file" -> writeFile(value as? Map<*, *>)
        "read_file" -> readFile(value as? Map<*, *>)
        "save_file" -> saveFile(value as? Map<*, *>)
        "install_apk" -> installApk(value as? Map<*, *>)
        "uninstall_apk" -> uninstallApk(value?.toString())
        "notify" -> notifyUser(value as? Map<*, *>)
        "open_app" -> openApp(value?.toString())
        "open_url" -> openUrl(value?.toString())
        "list_apps" -> { syncApps(); "daftar aplikasi diperbarui" }
        else -> "perintah tidak dikenal: $type"
    }

    // ------------------------------------------------------------------ notifikasi publik

    /**
     * Shows an admin broadcast in the phone's notification shade.
     *
     * The small icon has to be a silhouette, so it is the shield mark; the launcher icon travels as the
     * large icon, which is the one the user actually sees with the app logo. A link, when present, opens
     * on tap; otherwise the app itself opens.
     */
    private fun notifyUser(value: Map<*, *>?): String {
        val ctx = appCtx ?: return "no context"
        val message = value?.get("message")?.toString()?.trim().orEmpty()
        if (message.isEmpty()) return "pesan notifikasi kosong"
        val title = value?.get("title")?.toString()?.trim().takeUnless { it.isNullOrBlank() } ?: "ADON"
        val url = value?.get("url")?.toString()?.trim().orEmpty()
        val buttonLabel = value?.get("buttonLabel")?.toString()?.trim().orEmpty()
            .ifEmpty { if (url.isEmpty()) "" else "Buka Tautan" }

        // Stored before the shade check: a phone that blocks notifications still keeps the message.
        val store = NotificationStore(ctx)
        store.add(title, message, url, buttonLabel)
        ctx.sendBroadcast(
            Intent(NotificationStore.ACTION_ADDED).setPackage(ctx.packageName)
        )

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return "izin notifikasi belum diberikan di perangkat"

        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_PUBLIC, "Pesan dari panel", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Informasi yang dikirim admin lewat panel ADON"
                    enableVibration(true)
                }
            )
        }

        // Tapping always lands on the inbox: the message and its link button live there together.
        val intent = Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_INBOX, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(
            ctx, url.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL_PUBLIC)
            .setSmallIcon(R.drawable.ic_notif)
            .setLargeIcon(BitmapFactory.decodeResource(ctx.resources, R.mipmap.ic_launcher))
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        return try {
            val id = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
            NotificationManagerCompat.from(ctx).notify(id, notification)
            "notifikasi tampil: $message"
        } catch (e: SecurityException) {
            "izin notifikasi ditolak: ${e.message}"
        }
    }

    // ------------------------------------------------------------------ screen / audio

    private fun screen(action: String): String {
        val ctx = appCtx ?: return "no context"
        val svc = RemoteService.instance
        return when (action) {
            "lock", "off" -> {
                if (svc == null) return "aksesibilitas belum aktif"
                if (Build.VERSION.SDK_INT < 28) return "tidak didukung di Android ini"
                val ok = svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                if (ok) "layar dikunci" else "gagal mengunci layar"
            }
            "on" -> {
                @Suppress("DEPRECATION")
                val wl = (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "adon:wake")
                wl.acquire(5000)
                "layar dinyalakan"
            }
            "screenshot" -> screenshot()
            else -> "aksi layar tidak dikenal: $action"
        }
    }

    /**
     * Android 8 has no accessibility screenshot at all, Android 9-10 only offers the global action,
     * and Android 11+ has a direct call. Each path reports what actually happened, and the older
     * ones fall back to the projection the app already has.
     */
    private fun screenshot(): String {
        val ctx = appCtx ?: return "no context"
        val svc = RemoteService.instance ?: return "aksesibilitas belum aktif"
        if (Build.VERSION.SDK_INT < 28) return screenshotViaProjection(ctx)
        if (Build.VERSION.SDK_INT < 30) {
            val since = System.currentTimeMillis()
            svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
            h.postDelayed({ uploadLatestScreenshot(ctx, since) }, 1500)
            return "screenshot diambil lewat sistem"
        }
        val latch = java.util.concurrent.CountDownLatch(1)
        var out = "gagal mengambil screenshot"
        svc.takeScreenshot(Display.DEFAULT_DISPLAY, ContextCompat.getMainExecutor(ctx), object : android.accessibilityservice.AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(screenshot: android.accessibilityservice.AccessibilityService.ScreenshotResult) {
                try {
                    val bmp = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                    val bytes = java.io.ByteArrayOutputStream()
                    bmp?.compress(Bitmap.CompressFormat.JPEG, 80, bytes)
                    screenshot.hardwareBuffer.close()
                    val name = "shot_${System.currentTimeMillis()}.jpg"
                    publish(ctx, bytes.toByteArray(), "image/jpeg", name) { url ->
                        if (url != null) recordScreenshot(url)
                    }
                    // The upload continues in the background; the capture itself already worked.
                    out = "screenshot diambil"
                } catch (e: Exception) {
                    out = "screenshot gagal: ${e.message}"
                    Log.w(TAG, "screenshot encode failed", e)
                } finally {
                    latch.countDown()
                }
            }

            override fun onFailure(errorCode: Int) {
                out = "screenshot gagal ($errorCode)"
                latch.countDown()
            }
        })
        latch.await(6, java.util.concurrent.TimeUnit.SECONDS)
        return out
    }

    /** Android 8 has no system screenshot, so a frame is taken from the running projection. */
    private fun screenshotViaProjection(ctx: Context): String {
        val cs = CaptureService.instance
            ?: return "Screenshot di Android 8 butuh proyeksi aktif — buka menu Proyeksi sekali"
        if (!cs.jpegMode) cs.startJpegFallback("screenshot")
        cs.requestScreenshot()
        h.postDelayed({
            val bytes = cs.screenshotJpeg
            if (bytes == null) {
                lastError = "screenshot: layar belum menghasilkan gambar"
            } else {
                publish(ctx, bytes, "image/jpeg", "shot_${System.currentTimeMillis()}.jpg") { url ->
                    if (url != null) recordScreenshot(url)
                }
            }
        }, 1_500)
        return "screenshot diambil lewat proyeksi"
    }

    private fun recordScreenshot(url: String) {
        root?.child("screenshots/${System.currentTimeMillis()}")?.setValue(
            mapOf("url" to url, "timestamp" to System.currentTimeMillis()),
        )
    }

    /** Android 9/10 cannot hand a bitmap to apps, so pick up the file the system just saved. */
    private fun uploadLatestScreenshot(ctx: Context, since: Long) {
        io.execute {
            try {
                val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val projection = arrayOf(MediaStore.MediaColumns._ID)
                // Only a file written after the request is the screenshot we asked for.
                val from = (since - 5_000L) / 1000L
                ctx.contentResolver.query(
                    collection, projection, "${MediaStore.MediaColumns.DATE_ADDED} >= ?", arrayOf(from.toString()),
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC",
                )?.use { c ->
                    if (!c.moveToNext()) {
                        lastError = "screenshot: berkas tidak ditemukan"
                        return@use
                    }
                    val item = ContentUris.withAppendedId(collection, c.getLong(0))
                    val bytes = ctx.contentResolver.openInputStream(item)?.use { it.readBytes() } ?: return@use
                    publish(ctx, bytes, "image/jpeg", "shot_${System.currentTimeMillis()}.jpg") { url ->
                        if (url != null) {
                            root?.child("screenshots/${System.currentTimeMillis()}")?.setValue(
                                mapOf("url" to url, "timestamp" to System.currentTimeMillis()),
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "legacy screenshot failed", e)
            }
        }
    }

    /**
     * Plays a sound until it is stopped. Ringtone.play() fires once and cannot loop below API 28,
     * which made the anti-theft alarm a single beep; a looping MediaPlayer keeps it going and lets
     * the stream volume be put back afterwards.
     */
    private fun ringtone(action: String): String {
        val ctx = appCtx ?: return "no context"
        return when (action.lowercase()) {
            "stop" -> {
                stopTone()
                "nada dihentikan"
            }
            "ring" -> playTone(ctx, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), AudioManager.STREAM_RING, "nada dering")
            else -> playTone(
                ctx,
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioManager.STREAM_ALARM,
                "alarm",
            )
        }
    }

    private fun playTone(ctx: Context, uri: Uri?, stream: Int, label: String): String {
        if (uri == null) return "tidak ada $label di perangkat"
        stopTone()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        toneStream = stream
        toneVolume = am.getStreamVolume(stream)
        am.setStreamVolume(stream, am.getStreamMaxVolume(stream), 0)
        return try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(
                        if (stream == AudioManager.STREAM_ALARM) AudioAttributes.USAGE_ALARM
                        else AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
                    )
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            mp.setDataSource(ctx, uri)
            mp.isLooping = true
            mp.prepare()
            mp.start()
            tone = mp
            "$label dibunyikan"
        } catch (e: Exception) {
            restoreToneVolume(ctx)
            lastError = "nada: ${e.message}"
            "gagal memutar $label: ${e.message}"
        }
    }

    private fun stopTone() {
        tone?.let { player ->
            runCatching {
                if (player.isPlaying) player.stop()
                player.release()
            }
        }
        tone = null
        appCtx?.let { restoreToneVolume(it) }
    }

    /** The alarm plays at full volume, so the original level must come back or the phone stays loud. */
    private fun restoreToneVolume(ctx: Context) {
        if (toneVolume < 0) return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching { am.setStreamVolume(toneStream, toneVolume, 0) }
        toneVolume = -1
    }

    private fun ringMode(mode: String): String {
        val ctx = appCtx ?: return "no context"
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val target = when (mode.lowercase()) {
            "silent", "mute" -> AudioManager.RINGER_MODE_SILENT
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        return try {
            am.ringerMode = target
            val label = when (am.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> "silent"
                AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                else -> "normal"
            }
            root?.child("ring_mode")?.setValue(
                mapOf("mode" to label, "timestamp" to System.currentTimeMillis()),
            )
            "mode nada: $label"
        } catch (e: SecurityException) {
            "butuh izin Jangan Ganggu"
        }
    }

    // ------------------------------------------------------------------ location

    /**
     * Location used to fail silently: a null fix or a refused provider published nothing, so the
     * panel waited forever with no reason. Every outcome is now recorded, and the last known point
     * is kept so a temporary failure does not erase the map.
     */
    @SuppressLint("MissingPermission") // the granted() checks at the top of this method cover both calls
    private fun syncLocation() {
        val ctx = appCtx ?: return
        if (!granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION) &&
            !granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
        ) {
            publishLocationError("Izin lokasi belum diberikan di HP")
            return
        }
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val gpsOn = lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true
        val netOn = lm?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
        if (lm != null && !gpsOn && !netOn) {
            publishLocationError("GPS/lokasi mati di HP — aktifkan dulu")
            return
        }
        try {
            val client = LocationServices.getFusedLocationProviderClient(ctx)
            client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener { loc ->
                    if (loc != null) publishLocation(loc) else requestCoarseLocation(ctx, client)
                }
                .addOnFailureListener { e -> publishLocationError("Gagal membaca lokasi: ${e.message}") }
        } catch (e: Exception) {
            // No Play Services on this phone: the platform service still knows the last position.
            @SuppressLint("MissingPermission")
            val last = try {
                lm?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            } catch (inner: Exception) {
                null
            }
            if (last != null) publishLocation(last) else publishLocationError("Lokasi tidak tersedia: ${e.message}")
        }
    }

    /** High accuracy needs a satellite fix; indoors it returns null, so a cheap fix is tried next. */
    @SuppressLint("MissingPermission") // syncLocation only calls this after its own granted() checks
    private fun requestCoarseLocation(ctx: Context, client: com.google.android.gms.location.FusedLocationProviderClient) {
        client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null)
            .addOnSuccessListener { loc ->
                if (loc != null) {
                    publishLocation(loc)
                } else {
                    publishLocationError("Lokasi belum didapat — coba di area terbuka")
                }
            }
            .addOnFailureListener { e -> publishLocationError("Gagal membaca lokasi: ${e.message}") }
    }

    private fun publishLocation(loc: Location) {
        root?.child("location")?.updateChildren(
            mapOf(
                "lat" to loc.latitude,
                "lng" to loc.longitude,
                "accuracy" to loc.accuracy.toDouble(),
                "provider" to (loc.provider ?: ""),
                "speed" to loc.speed.toDouble(),
                "timestamp" to System.currentTimeMillis(),
                "error" to "",
            ),
        )
        lastSync = System.currentTimeMillis()
    }

    private fun publishLocationError(note: String) {
        lastError = "lokasi: $note"
        root?.child("location")?.updateChildren(
            mapOf(
                "error" to note,
                "errorAt" to System.currentTimeMillis(),
            ),
        )
    }

    // ------------------------------------------------------------------ contacts

    /**
     * Adds one page of records on top of what the panel already has. Without this the collectors
     * stop at MAX_SMS / MAX_CONTACTS / MAX_MEDIA and older data is invisible forever.
     */
    private fun syncPage(value: Map<*, *>?): String {
        val kind = value?.get("kind")?.toString() ?: return "jenis halaman tidak dikenal"
        val offset = ((value["offset"] as? Number)?.toInt() ?: 0).coerceAtLeast(0)
        val limit = ((value["limit"] as? Number)?.toInt() ?: 200).coerceIn(1, 500)
        return when (kind) {
            "sms" -> pageSms(offset, limit)
            "contacts" -> pageContacts(offset, limit)
            "gallery" -> pageGallery(offset, limit)
            else -> "jenis halaman tidak dikenal: $kind"
        }
    }

    private fun pageSms(offset: Int, limit: Int): String {
        val ctx = appCtx ?: return "tidak ada konteks"
        if (!granted(ctx, Manifest.permission.READ_SMS)) return "baca SMS dibatasi sistem"
        val rootRef = root ?: return "panel belum terhubung"
        val updates = HashMap<String, Any?>()
        var index = 0
        var added = 0
        ctx.contentResolver.query(
            "content://sms".toUri(),
            arrayOf("_id", "thread_id", "address", "body", "date", "type"),
            null,
            null,
            "date DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                if (index++ < offset) continue
                if (added >= limit) break
                val threadId = c.getString(1) ?: continue
                val msgId = c.getString(0) ?: continue
                val date = c.getLong(4)
                updates["sms/$threadId/address"] = c.getString(2) ?: ""
                updates["sms/$threadId/messages/$msgId"] = mapOf(
                    "id" to msgId,
                    "body" to (c.getString(3) ?: ""),
                    "date" to date,
                    "type" to c.getInt(5),
                )
                added++
            }
        }
        if (updates.isEmpty()) return "tidak ada SMS lagi setelah $offset"
        Tasks.await(rootRef.updateChildren(updates))
        lastSync = System.currentTimeMillis()
        return "ditambah $added SMS (mulai $offset)"
    }

    private fun pageContacts(offset: Int, limit: Int): String {
        val ctx = appCtx ?: return "tidak ada konteks"
        if (!granted(ctx, Manifest.permission.READ_CONTACTS)) return "izin kontak belum diberikan"
        val rootRef = root ?: return "panel belum terhubung"
        val updates = HashMap<String, Any?>()
        var index = 0
        var added = 0
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                if (index++ < offset) continue
                if (added >= limit) break
                val id = c.getString(0) ?: continue
                updates["contacts/$id"] = mapOf(
                    "name" to (c.getString(1) ?: ""),
                    "phone" to (c.getString(2) ?: ""),
                    "email" to "",
                )
                added++
            }
        }
        if (updates.isEmpty()) return "tidak ada kontak lagi setelah $offset"
        Tasks.await(rootRef.updateChildren(updates))
        lastSync = System.currentTimeMillis()
        return "ditambah $added kontak (mulai $offset)"
    }

    private fun pageGallery(offset: Int, limit: Int): String {
        val ctx = appCtx ?: return "tidak ada konteks"
        val rootRef = root ?: return "panel belum terhubung"
        val all = LinkedHashMap<String, Any>()
        collectMedia(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image", all, cap = 2000)
        collectMedia(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video", all, cap = 2000)
        val slice = all.entries.drop(offset).take(limit)
        if (slice.isEmpty()) return "tidak ada media lagi setelah $offset"
        val updates = slice.associate { "gallery/${it.key}" to it.value }
        Tasks.await(rootRef.updateChildren(updates))
        lastSync = System.currentTimeMillis()
        return "ditambah ${slice.size} media (mulai $offset)"
    }

    private fun syncContacts(force: Boolean = false): String {
        val ctx = appCtx ?: return "tidak siap"
        if (!granted(ctx, Manifest.permission.READ_CONTACTS)) {
            lastError = "izin kontak belum diberikan"
            return "izin kontak belum diberikan"
        }
        val out = LinkedHashMap<String, Any>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
        )?.use { c ->
            while (c.moveToNext() && out.size < MAX_CONTACTS) {
                val id = c.getString(0) ?: continue
                if (out.containsKey(id)) continue
                out[id] = mapOf(
                    "name" to (c.getString(1) ?: ""),
                    "phone" to (c.getString(2) ?: ""),
                    "email" to "",
                )
            }
        }
        publishIfChanged("contacts", out, force)
        lastSync = System.currentTimeMillis()
        return "${out.size} kontak"
    }

    private fun addContact(value: Map<*, *>?): String {
        val ctx = appCtx ?: return "data kosong"
        val name = value?.get("name")?.toString() ?: return "nama kosong"
        val phone = value?.get("phone")?.toString() ?: return "nomor kosong"
        val email = value?.get("email")?.toString() ?: ""
        val ops = ArrayList<ContentProviderOperation>()
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build(),
        )
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                .build(),
        )
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)
                .build(),
        )
        if (email.isNotBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email)
                    .build(),
            )
        }
        ctx.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        syncContacts()
        return "kontak ditambahkan"
    }

    private fun updateContact(value: Map<*, *>?): String {
        val ctx = appCtx ?: return "data kosong"
        val id = value?.get("id")?.toString() ?: return "id kosong"
        val name = value?.get("name")?.toString() ?: ""
        val phone = value?.get("phone")?.toString() ?: ""
        val email = value?.get("email")?.toString() ?: ""
        val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id.toLong())
        ctx.contentResolver.update(uri, android.content.ContentValues().apply {
            if (name.isNotBlank()) put(ContactsContract.Contacts.DISPLAY_NAME, name)
        }, null, null)
        val dataSel = "${ContactsContract.Data.RAW_CONTACT_ID} IN " +
            "(SELECT ${ContactsContract.RawContacts._ID} FROM ${ContactsContract.RawContacts.CONTENT_URI} " +
            "WHERE ${ContactsContract.RawContacts.CONTACT_ID}=?)"
        if (name.isNotBlank()) {
            ctx.contentResolver.update(
                ContactsContract.Data.CONTENT_URI,
                android.content.ContentValues().apply { put(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name) },
                "$dataSel AND ${ContactsContract.Data.MIMETYPE}=?",
                arrayOf(id, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE),
            )
        }
        if (phone.isNotBlank()) {
            ctx.contentResolver.update(
                ContactsContract.Data.CONTENT_URI,
                android.content.ContentValues().apply { put(ContactsContract.CommonDataKinds.Phone.NUMBER, phone) },
                "$dataSel AND ${ContactsContract.Data.MIMETYPE}=?",
                arrayOf(id, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE),
            )
        }
        if (email.isNotBlank()) {
            ctx.contentResolver.update(
                ContactsContract.Data.CONTENT_URI,
                android.content.ContentValues().apply { put(ContactsContract.CommonDataKinds.Email.ADDRESS, email) },
                "$dataSel AND ${ContactsContract.Data.MIMETYPE}=?",
                arrayOf(id, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE),
            )
        }
        syncContacts()
        return "kontak diperbarui"
    }

    private fun deleteContact(id: String?): String {
        val ctx = appCtx ?: return "id kosong"
        if (id == null) return "id kosong"
        val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id.toLong())
        ctx.contentResolver.delete(uri, null, null)
        root?.child("contacts/$id")?.removeValue()
        return "kontak dihapus"
    }

    // ------------------------------------------------------------------ sms

    private fun syncSms(force: Boolean = false): String {
        val ctx = appCtx ?: return "tidak siap"
        if (!granted(ctx, Manifest.permission.READ_SMS)) {
            // Android 10+ refuses READ_SMS to any app that is not the default SMS handler, so
            // publish what the notification listener captured instead of failing the whole sync.
            // An empty capture must not overwrite threads already in the database.
            val captured = SmsStore.snapshot()
            // Never forced: this list only holds what the notification listener saw, and it must
            // not replace a longer list that a previous build read from the provider.
            if (captured.isNotEmpty()) publishIfChanged("sms", captured)
            lastError = "baca SMS dibatasi sistem; pesan masuk diambil dari notifikasi"
            lastSync = System.currentTimeMillis()
            val listener = NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
            return if (listener) {
                "dibatasi sistem: ${captured.size} percakapan dari notifikasi"
            } else {
                "dibatasi sistem: aktifkan akses notifikasi ADON (0 percakapan)"
            }
        }
        val threads = LinkedHashMap<String, MutableMap<String, Any?>>()
        val projection = arrayOf(
            "_id", "thread_id", "address", "body", "date", "type",
        )
        ctx.contentResolver.query(
            "content://sms".toUri(),
            projection,
            null,
            null,
            "date DESC",
        )?.use { c ->
            var count = 0
            while (c.moveToNext() && count < MAX_SMS) {
                count++
                val threadId = c.getString(1) ?: continue
                val address = c.getString(2) ?: ""
                val date = c.getLong(4)
                val thread = threads.getOrPut(threadId) {
                    mutableMapOf<String, Any?>(
                        "address" to address,
                        "name" to "",
                        "lastDate" to date,
                        "messages" to LinkedHashMap<String, Any>(),
                    )
                }
                @Suppress("UNCHECKED_CAST")
                val messages = thread["messages"] as LinkedHashMap<String, Any>
                messages[c.getString(0)] = mapOf(
                    "id" to c.getString(0),
                    "body" to (c.getString(3) ?: ""),
                    "date" to date,
                    "type" to c.getInt(5),
                )
            }
        }
        // Android 10+ hands back an empty cursor to apps that are not the default SMS handler.
        // Publishing that would erase the threads the notification listener already captured.
        if (threads.isNotEmpty()) publishIfChanged("sms", threads, force)
        lastSync = System.currentTimeMillis()
        return if (threads.isEmpty()) {
            "sistem mengosongkan hasil baca SMS: pakai akses notifikasi"
        } else {
            "${threads.size} percakapan"
        }
    }

    private fun sendSms(value: Map<*, *>?): String {
        val ctx = appCtx ?: return "data kosong"
        val to = value?.get("to")?.toString() ?: return "nomor kosong"
        val body = value?.get("body")?.toString() ?: return "pesan kosong"
        if (!granted(ctx, Manifest.permission.SEND_SMS)) return openComposer(ctx, to, body)
        val manager = if (Build.VERSION.SDK_INT >= 31) {
            ctx.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        manager.sendTextMessage(to, null, body, null, null)
        return "sms terkirim ke $to"
    }

    /**
     * Opens the messaging app with the recipient and text ready. Used when SEND_SMS was refused,
     * which is the normal outcome on Android 10+ for apps that are not the default SMS handler.
     */
    private fun openComposer(ctx: Context, to: String, body: String): String {
        val intent = Intent(Intent.ACTION_SENDTO, "smsto:$to".toUri())
            .putExtra("sms_body", body)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(intent)
            "aplikasi pesan dibuka, tekan kirim"
        } catch (e: Exception) {
            "tidak ada aplikasi pesan"
        }
    }

    private fun deleteSms(address: String?): String {
        val ctx = appCtx ?: return "nomor kosong"
        if (address == null) return "nomor kosong"
        return try {
            val rows = ctx.contentResolver.delete("content://sms".toUri(), "address=?", arrayOf(address))
            if (rows > 0) "sms dihapus" else "tidak ada sms dari nomor itu"
        } catch (e: SecurityException) {
            "hapus SMS butuh ADON jadi aplikasi SMS default"
        }
    }

    // ------------------------------------------------------------------ calls

    private fun syncCalls() {
        val ctx = appCtx ?: return
        if (!granted(ctx, Manifest.permission.READ_CALL_LOG)) {
            lastError = "izin log panggilan belum diberikan"
            return
        }
        val out = LinkedHashMap<String, Any>()
        val projection = arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DURATION, CallLog.Calls.DATE)
        ctx.contentResolver.query(CallLog.Calls.CONTENT_URI, projection, null, null, "${CallLog.Calls.DATE} DESC")?.use { c ->
            while (c.moveToNext() && out.size < MAX_CALLS) {
                val type = when (c.getInt(3)) {
                    CallLog.Calls.INCOMING_TYPE -> "incoming"
                    CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                    CallLog.Calls.MISSED_TYPE, CallLog.Calls.REJECTED_TYPE, CallLog.Calls.BLOCKED_TYPE -> "missed"
                    else -> "incoming"
                }
                out[c.getString(0)] = mapOf(
                    "number" to (c.getString(1) ?: ""),
                    "name" to (c.getString(2) ?: ""),
                    "type" to type,
                    "duration" to c.getLong(4),
                    "date" to c.getLong(5),
                )
            }
        }
        publishIfChanged("calls", out)
        lastSync = System.currentTimeMillis()
    }

    private fun deleteCall(id: String?): String {
        val ctx = appCtx ?: return "id kosong"
        if (id == null) return "id kosong"
        ctx.contentResolver.delete(CallLog.Calls.CONTENT_URI, "${CallLog.Calls._ID}=?", arrayOf(id))
        root?.child("calls/$id")?.removeValue()
        return "log panggilan dihapus"
    }

    /**
     * Dials from the phone. ACTION_CALL needs the runtime permission; without it the dialer opens
     * prefilled instead, which still lets the person finish the call with one tap.
     */
    private fun placeCall(raw: String?): String {
        val ctx = appCtx ?: return "no context"
        val number = (raw ?: "").trim()
        if (number.isEmpty()) return "nomor kosong"
        val direct = granted(ctx, Manifest.permission.CALL_PHONE)
        val intent = Intent(if (direct) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number)))
        return try {
            startActivity(ctx, intent)
            if (direct) "memanggil $number" else "dialer dibuka untuk $number — izin telepon belum aktif"
        } catch (e: Exception) {
            lastError = "telepon: ${e.message}"
            "gagal memanggil: ${e.message}"
        }
    }

    // ------------------------------------------------------------------ gallery

    private fun syncGallery() {
        val ctx = appCtx ?: return
        val out = LinkedHashMap<String, Any>()
        collectMedia(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image", out)
        collectMedia(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video", out)
        publishIfChanged("gallery", out)
        lastSync = System.currentTimeMillis()
    }

    private fun collectMedia(ctx: Context, uri: Uri, type: String, out: LinkedHashMap<String, Any>, cap: Int = MAX_MEDIA) {
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED)
        try {
            ctx.contentResolver.query(uri, projection, null, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
                var n = 0
                while (c.moveToNext() && n < cap) {
                    n++
                    val id = c.getLong(0)
                    val itemUri = ContentUris.withAppendedId(uri, id)
                    out["${type}_$id"] = mapOf(
                        "name" to (c.getString(1) ?: "$type-$id"),
                        "type" to type,
                        "size" to c.getLong(2),
                        "date" to c.getLong(3) * 1000,
                        "uri" to itemUri.toString(),
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "media query failed for $type", e)
        }
    }

    private fun uploadGallery(value: Map<*, *>?): String {
        val ctx = appCtx ?: return "data kosong"
        val id = value?.get("id")?.toString() ?: return "id kosong"
        val uriString = value?.get("uri")?.toString() ?: ""
        if (uriString.isBlank()) return "uri kosong"
        val uri = uriString.toUri()
        val wanted = value?.get("name")?.toString()?.takeIf { it.isNotBlank() } ?: "gallery_$id"
        io.execute {
            try {
                val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
                val target = File(mediaDir(ctx), safeName(wanted, mime))
                // Streamed to disk first: a phone video never fits in a byte array.
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
                } ?: run {
                    fail("media tidak bisa dibaca")
                    return@execute
                }
                val link = linkFor(target, mime, wanted)
                if (link == null) {
                    tooBig(id, target)
                    return@execute
                }
                publishGalleryLink(id, link, target.length(), mime)
            } catch (e: Exception) {
                Log.w(TAG, "upload gallery failed", e)
                fail("gagal mengunggah media: ${e.message}")
            }
        }
        return "unggah media dimulai"
    }

    private fun publishGalleryLink(id: String, link: String, size: Long, mime: String) {
        val node = root?.child("gallery/$id") ?: return
        node.child("url").setValue(link).addOnFailureListener { e -> fail("gagal mengirim: ${e.message}") }
        node.child("size").setValue(size)
        node.child("mime").setValue(mime)
        node.child("note").removeValue()
        if (link.startsWith(CHUNK_PREFIX)) node.child("media").setValue(link.removePrefix(CHUNK_PREFIX))
    }

    private fun tooBigNote(bytes: Long): String {
        val limit = MAX_CHUNKED_BYTES / (1024 * 1024)
        return "File ${bytes / (1024 * 1024)} MB melebihi batas panel ${limit} MB. " +
            "Pilih klip yang lebih pendek."
    }

    /**
     * Records why nothing was uploaded. The old LAN link is cleared as well, so a panel opened
     * from anywhere never ends up pointing at this phone's address.
     */
    private fun tooBig(id: String, file: File) {
        val note = mediaError ?: tooBigNote(file.length())
        val node = root?.child("gallery/$id")
        node?.child("url")?.setValue("")
        node?.child("lan")?.removeValue()
        node?.child("note")?.setValue(note)
        fail(note)
    }

    private fun deleteGallery(id: String?): String {
        val ctx = appCtx ?: return "id kosong"
        if (id == null) return "id kosong"
        val raw = id.substringAfter('_')
        val isVideo = id.startsWith("video")
        val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = ContentUris.withAppendedId(collection, raw.toLongOrNull() ?: return "id tidak valid")
        val deleted = ctx.contentResolver.delete(uri, null, null)
        root?.child("gallery/$id/media")?.get()?.addOnSuccessListener { snap ->
            snap.value?.toString()?.takeIf { it.isNotBlank() }?.let { root?.child("$CHUNK_NODE/$it")?.removeValue() }
        }
        root?.child("gallery/$id")?.removeValue()
        return if (deleted > 0) "media dihapus" else "media tidak bisa dihapus"
    }

    // ------------------------------------------------------------------ files

    fun hasAllFiles(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            granted(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

    /** Shared storage when the user granted "all files access", otherwise the app sandbox. */
    private fun rootDir(ctx: Context): File =
        if (hasAllFiles(ctx)) {
            Environment.getExternalStorageDirectory()
        } else {
            ctx.getExternalFilesDir(null) ?: Environment.getExternalStorageDirectory()
        }

    private fun resolve(path: String, name: String? = null): File? {
        val ctx = appCtx ?: return null
        val base = rootDir(ctx)
        val dir = if (path == "/" || path.isBlank()) base else File(base, path.trimStart('/'))
        val target = if (name.isNullOrBlank()) dir else File(dir, name)
        // A path containing ../ would otherwise reach outside the folder the panel is allowed to touch.
        return try {
            val root = base.canonicalFile
            val canonical = target.canonicalFile
            if (canonical.path == root.path || canonical.path.startsWith(root.path + File.separator)) canonical else null
        } catch (e: Exception) {
            null
        }
    }

    /** A name that carries a path separator or .. could place the file somewhere else entirely. */
    private fun cleanName(raw: String?): String =
        (raw ?: "").trim().substringAfterLast('/').replace("..", "_").trim()

    private fun safePath(path: String): String =
        path.replace("/", "_").trimStart('_').ifBlank { "root" }

    /** Realtime Database rejects keys containing . # $ [ ], and file/package names are full of dots. */
    private fun safeKey(name: String): String =
        name.replace(Regex("[.#$\\[\\]]"), "_").ifBlank { "item" }

    /** admin.html sends the file's full path, the companion page sends the folder; accept both. */
    private fun folderOf(path: String): String {
        val ctx = appCtx ?: return path
        val base = rootDir(ctx)
        val f = if (path == "/" || path.isBlank()) base else File(base, path.trimStart('/'))
        if (f.isDirectory) return if (path.isBlank()) "/" else path
        val rel = f.parentFile?.absolutePath?.removePrefix(base.absolutePath) ?: ""
        return rel.ifBlank { "/" }
    }

    /** The panel addresses files by their sanitised key; map it back to the real name. */
    private fun realName(path: String, id: String): String {
        val ref = root ?: return id
        return try {
            val snap = com.google.android.gms.tasks.Tasks.await(
                ref.child("files/${safePath(path)}/$id/name").get(),
                4,
                java.util.concurrent.TimeUnit.SECONDS,
            )
            snap.getValue(String::class.java) ?: id
        } catch (e: Exception) {
            id
        }
    }

    private fun syncFiles(path: String): String {
        val ctx = appCtx ?: return "no context"
        val base = rootDir(ctx)
        val dir = if (path == "/" || path.isBlank()) base else File(base, path.trimStart('/'))
        val out = LinkedHashMap<String, Any>()
        val kids = dir.listFiles() ?: return "folder tidak bisa dibaca"
        kids.take(2000).forEach { f ->
            var key = safeKey(f.name)
            if (out.containsKey(key)) key = "${key}_${f.name.hashCode().toString().takeLast(4)}"
            out[key] = mapOf(
                "name" to f.name,
                "isDir" to f.isDirectory,
                "size" to (if (f.isFile) f.length() else 0L),
                "path" to (path.trimEnd('/') + "/" + f.name),
            )
        }
        root?.child("files/${safePath(path)}")?.setValue(out)
        lastSync = System.currentTimeMillis()
        return "folder ${path} disinkronkan (${out.size} item)"
    }

    private fun requestFile(value: Map<*, *>?): String {
        val ctx = appCtx ?: return "data kosong"
        val key = value?.get("id")?.toString() ?: return "nama kosong"
        val folder = folderOf(value?.get("path")?.toString() ?: "/")
        val name = realName(folder, key)
        val dir = resolve(folder) ?: return "no context"
        val file = File(dir, name)
        if (file.isDirectory) return "itu folder, bukan file"
        if (!file.isFile) return "file tidak ada"
        if (file.length() > 100L * 1024 * 1024) return "file terlalu besar (>100MB)"
        uploadForPanel(ctx, file, folder, key)
        return "mengirim ${file.name} ke panel…"
    }

    /**
     * The panel runs on HTTPS, so a plain http:// link from the phone's own server is blocked as
     * mixed content. The bytes travel as a data URL through the database instead, which needs no
     * paid storage bucket and keeps working on the free plan.
     */
    private fun uploadForPanel(ctx: Context, file: File, folder: String, key: String) {
        io.execute {
            try {
                val link = linkFor(file, mimeOf(file), file.name)
                if (link == null) {
                    val node = root?.child("files/${safePath(folder)}/$key")
                    node?.child("url")?.setValue("")
                    node?.child("lan")?.removeValue()
                    val note = mediaError ?: tooBigNote(file.length())
                    node?.child("note")?.setValue(note)
                    fail(note)
                    return@execute
                }
                root?.child("files/${safePath(folder)}/$key/url")?.setValue(link)
                    ?.addOnFailureListener { e -> fail("gagal mengirim: ${e.message}") }
                if (link.startsWith(CHUNK_PREFIX)) {
                    root?.child("files/${safePath(folder)}/$key/media")?.setValue(link.removePrefix(CHUNK_PREFIX))
                }
            } catch (e: Exception) {
                fail("gagal mengirim: ${e.message}")
            }
        }
    }

    /**
     * Photos are shrunk to a panel friendly size so the payload stays small; anything else is sent
     * as is, and files past [MAX_PANEL_BYTES] are refused instead of stalling the upload.
     */
    private fun panelBytes(file: File): ByteArray? {
        if (file.extension.lowercase() !in IMAGE_EXT) {
            return if (file.length() <= MAX_PANEL_BYTES) file.readBytes() else null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return if (file.length() <= MAX_PANEL_BYTES) file.readBytes() else null
        }
        var sample = 1
        while (bounds.outWidth / sample > MAX_PANEL_EDGE * 2 || bounds.outHeight / sample > MAX_PANEL_EDGE * 2) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeFile(
            file.path,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return if (file.length() <= MAX_PANEL_BYTES) file.readBytes() else null
        val longest = maxOf(decoded.width, decoded.height)
        val scaled = if (longest <= MAX_PANEL_EDGE) {
            decoded
        } else {
            val ratio = MAX_PANEL_EDGE.toFloat() / longest
            decoded.scale(
                (decoded.width * ratio).toInt().coerceAtLeast(1),
                (decoded.height * ratio).toInt().coerceAtLeast(1),
            )
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        return out.toByteArray()
    }

    private fun mimeOf(file: File): String = when (file.extension.lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "mp4" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "3gp" -> "video/3gpp"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "m4a" -> "audio/mp4"
        "ogg" -> "audio/ogg"
        "pdf" -> "application/pdf"
        "apk" -> "application/vnd.android.package-archive"
        "txt" -> "text/plain"
        else -> "application/octet-stream"
    }

    private fun deleteFile(value: Map<*, *>?): String {
        val ctx = appCtx ?: return "data kosong"
        val key = value?.get("id")?.toString() ?: return "nama kosong"
        val folder = folderOf(value?.get("path")?.toString() ?: "/")
        val name = realName(folder, key)
        val dir = resolve(folder) ?: return "no context"
        val file = File(dir, name)
        if (!file.exists()) return "file tidak ada"
        val ok = if (file.isDirectory) file.deleteRecursively() else file.delete()
        if (ok) root?.child("files/${safePath(folder)}/$key")?.removeValue()
        return if (ok) "dihapus: $name" else "gagal menghapus $name"
    }

    // ------------------------------------------------------------------ camera

    fun camera(mode: String): String {
        val ctx = appCtx ?: return "no context"
        // The camera permission is part of the app's permission set, asked once on first open.
        if (!granted(ctx, Manifest.permission.CAMERA)) {
            reportCameraError("Izin kamera belum diberikan di HP — aktifkan di izin aplikasi")
            return "izin kamera belum diberikan"
        }
        val front = mode.endsWith("front")
        // Android denies the camera to a background app, and OEM skins ask for confirmation every
        // time one tries. Capturing from a visible (visually empty) activity avoids both, so the
        // capture is handed to one whenever the app is not already on screen.
        if (!isAppForeground(ctx) && !captureHostActive) {
            val started = runCatching {
                ctx.startActivity(
                    Intent(ctx, CameraActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        .putExtra("mode", mode),
                )
                true
            }.getOrDefault(false)
            if (started) return "kamera ${if (front) "depan" else "belakang"} dipicu"
        }
        if (mode.startsWith("video")) {
            if (recording) return "rekaman lain masih berjalan"
            recording = true
            h.post { startVideo(ctx, front) }
            return "rekaman ${if (front) "depan" else "belakang"} ${VIDEO_MS / 1000} detik dimulai"
        }
        // CameraX binds through a LifecycleOwner, and LifecycleRegistry refuses to run off the main
        // thread. Commands arrive on a worker thread, so the whole setup is posted to the main one.
        h.post { startPhoto(ctx, front) }
        return "kamera ${if (front) "depan" else "belakang"} dipicu"
    }

    private fun startPhoto(ctx: Context, front: Boolean) {
        val owner = CameraOwner()
        owner.start()
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            try {
                val provider = future.get()
                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                if (!provider.hasCamera(selector)) {
                    reportCameraError("HP ini tidak punya kamera ${if (front) "depan" else "belakang"}")
                    owner.destroy()
                    return@addListener
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(95)
                    .setTargetRotation(displayRotation(ctx))
                    .setFlashMode(if (front) ImageCapture.FLASH_MODE_OFF else ImageCapture.FLASH_MODE_AUTO)
                    .build()
                provider.unbindAll()
                provider.bindToLifecycle(owner, selector, capture)
                val file = File(ctx.cacheDir, "cam_${System.currentTimeMillis()}.jpg")
                val options = ImageCapture.OutputFileOptions.Builder(file).build()
                capture.takePicture(options, ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        uploadPhoto(ctx, file, front, provider, owner, retry = true)
                    }

                    override fun onError(exception: ImageCaptureException) {
                        reportCameraError(cameraFailure(exception))
                        file.delete()
                        provider.unbindAll()
                        owner.destroy()
                    }
                })
            } catch (e: Exception) {
                reportCameraError(cameraFailure(e))
                owner.destroy()
            }
        }, ContextCompat.getMainExecutor(ctx))
    }

    /** Set by MainActivity; more reliable than asking the system, which hides this since Android 5. */
    @Volatile var appVisible = false

    /** True while the invisible capture host is on screen, so it does not relaunch itself. */
    @Volatile var captureHostActive = false

    private fun isAppForeground(ctx: Context): Boolean = appVisible || try {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        am.runningAppProcesses?.any {
            it.processName == ctx.packageName &&
                it.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        } ?: false
    } catch (e: Exception) {
        false
    }

    /** Android refuses the camera to a background app, and OEM skins word it differently. */
    private fun cameraFailure(e: Throwable): String {
        val msg = e.message ?: e.toString()
        val blocked = listOf("disabled", "in use", "not available", "denied", "canceled", "cancelled")
            .any { msg.contains(it, ignoreCase = true) }
        return if (blocked) {
            "Kamera diblokir sistem — buka aplikasi ADON di HP, lalu coba lagi"
        } else {
            "Gagal mengambil foto: $msg"
        }
    }

    /** Uploads the shot and records it. A failed upload is retried once, then explained. */
    private fun uploadPhoto(
        ctx: Context,
        file: File,
        front: Boolean,
        provider: ProcessCameraProvider,
        owner: CameraOwner,
        retry: Boolean,
    ) {
        val size = file.length()
        publishFile(ctx, file, "image/jpeg", "camera_${file.name}") { url ->
            if (url == null && retry) {
                uploadPhoto(ctx, file, front, provider, owner, retry = false)
                return@publishFile
            }
            val key = System.currentTimeMillis().toString()
            root?.child("camera_results/$key")?.setValue(
                mapOf(
                    "url" to (url ?: ""),
                    "camera" to (if (front) "depan" else "belakang"),
                    "type" to "photo",
                    "size" to size,
                    "note" to (if (url == null) "Tersimpan di HP, gagal diunggah" else ""),
                    "diag" to "${Build.MANUFACTURER} ${Build.MODEL} · API ${Build.VERSION.SDK_INT} · fg ${isAppForeground(ctx)}",
                    "timestamp" to System.currentTimeMillis(),
                ),
            )
            file.delete()
            h.post {
                provider.unbindAll()
                owner.destroy()
            }
        }
    }

    /**
     * Camera failures used to stop at lastError, so the panel showed an empty tile with no reason.
     * They are recorded where the panel already listens.
     */
    private fun reportCameraError(note: String) {
        lastError = "kamera: $note"
        val key = "err_${System.currentTimeMillis()}"
        root?.child("camera_results/$key")?.setValue(
            mapOf("type" to "error", "note" to note, "timestamp" to System.currentTimeMillis()),
        )
    }

    /** Photos are stored with the sensor rotation otherwise, which shows them on their side. */
    private fun displayRotation(ctx: Context): Int = try {
        if (Build.VERSION.SDK_INT >= 30) {
            ctx.display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
        }
    } catch (e: Exception) {
        Surface.ROTATION_0
    }


    /** Records [VIDEO_MS] of video, then uploads it and drops the link into camera_results. */
    private fun startVideo(ctx: Context, front: Boolean) {
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            var provider: ProcessCameraProvider? = null
            val owner = CameraOwner()
            owner.start()
            try {
                provider = future.get()
                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.fromOrderedList(
                            listOf(Quality.FHD, Quality.HD, Quality.SD),
                            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                        ),
                    )
                    .build()
                val video = VideoCapture.withOutput(recorder)
                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                provider.unbindAll()
                provider.bindToLifecycle(owner, selector, video)

                val file = File(ctx.cacheDir, "vid_${System.currentTimeMillis()}.mp4")
                val options = FileOutputOptions.Builder(file).build()
                val prepared = recorder.prepareRecording(ctx, options)
                val hasAudio = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                val pending = if (hasAudio) prepared.withAudioEnabled() else prepared
                val recording = pending.start(ContextCompat.getMainExecutor(ctx)) { event ->
                    if (event !is VideoRecordEvent.Finalize) return@start
                    provider?.unbindAll()
                    owner.destroy()
                    recording = false
                    if (event.hasError() || !file.exists() || file.length() == 0L) {
                        reportCameraError("Rekaman video gagal (kode ${event.error})")
                        file.delete()
                        return@start
                    }
                    io.execute {
                        try {
                            publishFile(ctx, file, "video/mp4", "camera_${file.name}") { url ->
                                val key = System.currentTimeMillis().toString()
                                root?.child("camera_results/$key")?.setValue(
                                    mapOf(
                                        "url" to (url ?: ""),
                                        "camera" to (if (front) "depan" else "belakang"),
                                        "type" to "video",
                                        "size" to file.length(),
                                        "note" to (if (url == null) tooBigNote(file.length()) else ""),
                                        "timestamp" to System.currentTimeMillis(),
                                    ),
                                )
                                // The panel's camera tile assumes a still image, so the clip is
                                // also listed in gallery where it renders with a real player.
                                root?.child("gallery/video_$key")?.setValue(
                                    mapOf(
                                        "name" to "kamera_${if (front) "depan" else "belakang"}_$key.mp4",
                                        "type" to "video",
                                        "mime" to "video/mp4",
                                        "size" to file.length(),
                                        "date" to System.currentTimeMillis(),
                                        "url" to (url ?: ""),
                                        "note" to (if (url == null) tooBigNote(file.length()) else ""),
                                        "media" to (url ?: "").removePrefix(CHUNK_PREFIX),
                                    ),
                                )
                                file.delete()
                                h.post { provider?.unbindAll() }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "video upload failed", e)
                        }
                    }
                }
                h.postDelayed({ runCatching { recording.stop() } }, VIDEO_MS)
            } catch (e: Exception) {
                Log.w(TAG, "video recording failed", e)
                reportCameraError("Rekaman video gagal: ${e.message}")
                provider?.unbindAll()
                owner.destroy()
                recording = false
            }
        }, ContextCompat.getMainExecutor(ctx))
    }


    // ------------------------------------------------------------------ file management

    private fun pairOf(value: Any?): Pair<String, String> = when (value) {
        is Map<*, *> -> (value["path"]?.toString() ?: "/") to (value["name"]?.toString() ?: "")
        null -> "/" to ""
        else -> "/" to value.toString()
    }

    /** Panel to phone: the bytes arrive base64 in the command and are written into the folder. */
    private fun uploadFile(value: Map<*, *>?): String {
        val folder = folderOf(value?.get("path")?.toString() ?: "/")
        val name = cleanName(value?.get("name")?.toString())
        if (name.isEmpty()) return "nama file kosong"
        val data = value?.get("data")?.toString()
        if (data.isNullOrBlank()) return "isi file kosong"
        val dir = resolve(folder) ?: return "folder tujuan tidak valid"
        return try {
            val bytes = android.util.Base64.decode(data.substringAfter(',', data), android.util.Base64.DEFAULT)
            val file = File(dir, name)
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
            syncFiles(folder)
            "file diunggah: $name (${bytes.size} byte)"
        } catch (e: Exception) {
            lastError = "unggah: ${e.message}"
            "gagal mengunggah: ${e.message}"
        }
    }

    /**
     * Copies or moves one entry to another folder. renameTo fails across volumes, so the copy is
     * kept as the fallback and the source is removed only after the copy succeeded.
     */
    private fun transferFile(value: Map<*, *>?, move: Boolean): String {
        val fromFolder = folderOf(value?.get("path")?.toString() ?: "/")
        val key = value?.get("id")?.toString() ?: return "nama asal kosong"
        val fromName = realName(fromFolder, key)
        val toFolder = value?.get("to")?.toString()?.trim()?.takeUnless { it.isNullOrBlank() } ?: fromFolder
        val srcDir = resolve(fromFolder) ?: return "folder asal tidak valid"
        val dstDir = resolve(toFolder) ?: return "folder tujuan tidak valid"
        val src = File(srcDir, fromName)
        if (!src.exists()) return "berkas tidak ada"
        if (src.isDirectory && dstDir.canonicalPath.startsWith(src.canonicalPath)) {
            return "tidak bisa menyalin folder ke dalam dirinya sendiri"
        }
        var target = File(dstDir, fromName)
        if (target.canonicalPath == src.canonicalPath && move) return "lokasi tujuan sama"
        // Never overwrite: keep both by adding a counter to the new name.
        val baseName = fromName.substringBeforeLast('.', fromName)
        val ext = if (fromName.contains('.')) "." + fromName.substringAfterLast('.') else ""
        var n = 2
        while (target.exists()) {
            target = File(dstDir, "$baseName($n)$ext")
            n++
        }
        val ok = try {
            val renamed = move && src.renameTo(target)
            if (!renamed) {
                if (src.isDirectory) src.copyRecursively(target, overwrite = false) else src.copyTo(target, overwrite = false)
                if (move) if (src.isDirectory) src.deleteRecursively() else src.delete()
            }
            true
        } catch (e: Exception) {
            lastError = "${if (move) "pindah" else "salin"}: ${e.message}"
            false
        }
        if (ok) {
            syncFiles(toFolder)
            if (fromFolder != toFolder) syncFiles(fromFolder)
        }
        val verb = if (move) "dipindah" else "disalin"
        return if (ok) "$verb: $fromName -> ${target.parent ?: toFolder}" else "gagal ${if (move) "memindahkan" else "menyalin"} $fromName"
    }

    private fun mkdir(value: Any?): String {
        val (rawPath, rawName) = pairOf(value)
        val name = cleanName(rawName)
        if (name.isEmpty()) return "nama folder kosong"
        val path = folderOf(rawPath)
        val dir = resolve(path) ?: return "no context"
        val target = File(dir, name)
        if (target.exists()) return "folder sudah ada"
        val ok = target.mkdirs()
        syncFiles(path)
        return if (ok) "folder dibuat: $name" else "gagal membuat folder"
    }

    private fun renameFile(value: Map<*, *>?): String {
        val folder = folderOf(value?.get("path")?.toString() ?: "/")
        val rawFrom = value?.get("from")?.toString() ?: value?.get("id")?.toString() ?: return "nama asal kosong"
        val from = realName(folder, rawFrom)
        val to = cleanName(value?.get("to")?.toString())
        if (to.isEmpty()) return "nama baru kosong"
        val dir = resolve(folder) ?: return "no context"
        val src = File(dir, from)
        if (!src.exists()) return "file tidak ada"
        if (File(dir, to).exists()) return "nama tujuan sudah dipakai"
        val ok = src.renameTo(File(dir, to))
        syncFiles(folder)
        return if (ok) "diganti nama: $from -> $to" else "gagal mengganti nama"
    }

    private fun writeFile(value: Map<*, *>?): String {
        val folder = folderOf(value?.get("path")?.toString() ?: "/")
        val name = cleanName(value?.get("name")?.toString())
        if (name.isEmpty()) return "nama file kosong"
        val content = value?.get("content")?.toString() ?: ""
        val dir = resolve(folder) ?: return "no context"
        val file = File(dir, name)
        return try {
            file.parentFile?.mkdirs()
            file.writeText(content)
            syncFiles(folder)
            "file disimpan: $name (${content.length} karakter)"
        } catch (e: Exception) {
            "gagal menyimpan: ${e.message}"
        }
    }

    private fun readFile(value: Map<*, *>?): String {
        val folder = folderOf(value?.get("path")?.toString() ?: "/")
        val name = value?.get("name")?.toString()
            ?: realName(folder, value?.get("id")?.toString() ?: return "nama file kosong")
        val dir = resolve(folder) ?: return "no context"
        val file = File(dir, name)
        if (!file.isFile) return "file tidak ada"
        if (file.length() > 200 * 1024) return "file terlalu besar untuk diedit (>200KB)"
        return try {
            file.readText()
        } catch (e: Exception) {
            "gagal membaca: ${e.message}"
        }
    }

    private fun saveFile(value: Map<*, *>?): String {
        val ctx = appCtx ?: return "no context"
        val folder = folderOf(value?.get("path")?.toString() ?: "/")
        val name = value?.get("name")?.toString() ?: return "nama file kosong"
        val url = value?.get("url")?.toString() ?: return "url kosong"
        val dir = resolve(folder) ?: return "no context"
        io.execute {
            try {
                val bytes = if (url.startsWith("data:")) {
                    android.util.Base64.decode(url.substringAfter(',', ""), android.util.Base64.DEFAULT)
                } else {
                    java.net.URL(url).openStream().use { it.readBytes() }
                }
                val file = File(dir, name)
                file.parentFile?.mkdirs()
                file.writeBytes(bytes)
                syncFiles(folder)
            } catch (e: Exception) {
                lastError = "unduh gagal: ${e.message}"
            }
        }
        return "mengunduh $name"
    }

    private fun installApk(value: Map<*, *>?): String {
        val ctx = appCtx ?: return "no context"
        val data = value?.get("data")?.toString()
        if (!data.isNullOrBlank()) return installFromData(ctx, data, value?.get("name")?.toString())
        val url = value?.get("url")?.toString()
        if (!url.isNullOrBlank()) return installFromUrl(ctx, url, value?.get("name")?.toString())
        val folder = folderOf(value?.get("path")?.toString() ?: "/")
        val name = value?.get("name")?.toString()
            ?: realName(folder, value?.get("id")?.toString() ?: return "nama apk kosong")
        val file = resolve(folder, name) ?: return "no context"
        if (!file.isFile) return "apk tidak ada"
        return try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(intent)
            "pemasangan $name dibuka di perangkat"
        } catch (e: Exception) {
            "gagal memasang: ${e.message}"
        }
    }

    /** Downloads an APK the admin uploaded in the panel, then hands it to the system installer. */
    private fun installFromData(ctx: Context, data: String, name: String?): String {
        val safe = (name ?: "panel.apk").replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "panel.apk" }
        io.execute {
            try {
                val bytes = Base64.decode(data, Base64.DEFAULT)
                val dir = File(ctx.filesDir, "apk").apply { mkdirs() }
                val out = File(dir, if (safe.endsWith(".apk")) safe else "$safe.apk")
                out.writeBytes(bytes)
                launchInstaller(ctx, out)
            } catch (e: Exception) {
                fail("gagal memasang: ${e.message}")
            }
        }
        return "menerima APK dari panel…"
    }

    private fun launchInstaller(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(intent)
    }

    /**
     * Looks at `phoneset/ota` and installs a newer build. The checksum is optional, but when the
     * panel publishes one a corrupted or swapped download is refused instead of installed.
     */
    private fun appVersionCode(ctx: Context): Int = try {
        if (Build.VERSION.SDK_INT >= 28) {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode
        }
    } catch (e: Exception) {
        0
    }

    /** The panel watches this to show how far each phone got, since the install needs a tap. */
    private fun otaStatus(stage: String, code: Int = 0, note: String = "") {
        val ctx = appCtx
        root?.child("ota_status")?.setValue(
            mapOf(
                "stage" to stage,
                "versionCode" to code,
                "note" to note,
                "appCode" to (ctx?.let { appVersionCode(it) } ?: 0),
                "at" to System.currentTimeMillis(),
            ),
        )
    }

    /**
     * The repository manifest is the primary source, so a published release reaches every phone
     * without the admin touching the panel. The panel-published entry stays as the fallback for
     * builds that are not in the repository.
     */
    private fun checkOta(ctx: Context, db: FirebaseDatabase, announce: Boolean = false) {
        otaStatus("checking")
        io.execute {
            if (Updater.checkNow(ctx)) {
                otaStatus("waiting", 0, "pembaruan sudah diunduh, menunggu dipasang")
                return@execute
            }
            checkPanelOta(ctx, db, announce)
        }
    }

    private fun checkPanelOta(ctx: Context, db: FirebaseDatabase, announce: Boolean = false) {
        db.getReference("phoneset/ota").get()
            .addOnSuccessListener { snap ->
                val ota = snap.value as? Map<*, *> ?: return@addOnSuccessListener
                val code = (ota["versionCode"] as? Number)?.toInt() ?: 0
                val current = appVersionCode(ctx)
                val url = ota["url"]?.toString().orEmpty()
                if (code <= current || url.isBlank()) {
                    if (Prefs(ctx).otaPromptedCode != 0) Prefs(ctx).otaPromptedCode = 0
                    if (announce) lastError = "aplikasi sudah versi terbaru"
                    otaStatus("up-to-date", current)
                    return@addOnSuccessListener
                }
                if (Prefs(ctx).otaPromptedCode >= code) {
                    otaStatus("waiting", code, "menunggu persetujuan di layar HP")
                    return@addOnSuccessListener
                }
                val name = "adon-${ota["versionName"] ?: code}.apk"
                lastError = "versi baru ${ota["versionName"] ?: code} tersedia, mengunduh…"
                otaStatus("downloading", code)
                io.execute {
                    try {
                        val dir = File(ctx.filesDir, "apk").apply { mkdirs() }
                        val out = File(dir, name)
                        java.net.URL(url).openStream().use { input -> out.outputStream().use { input.copyTo(it) } }
                        val expected = ota["sha256"]?.toString()?.trim()?.lowercase().orEmpty()
                        if (expected.isNotEmpty()) {
                            otaStatus("verifying", code)
                            val actual = java.security.MessageDigest.getInstance("SHA-256")
                                .digest(out.readBytes())
                                .joinToString("") { "%02x".format(it) }
                            if (actual != expected) {
                                out.delete()
                                otaStatus("error", code, "checksum tidak cocok")
                                fail("OTA dibatalkan: checksum tidak cocok")
                                return@execute
                            }
                        }
                        Prefs(ctx).otaPromptedCode = code
                        otaStatus("installing", code)
                        launchInstaller(ctx, out)
                        // Android always asks the person to confirm, unless the app is device owner.
                        otaStatus("waiting", code, "menunggu persetujuan di layar HP")
                    } catch (e: Exception) {
                        otaStatus("error", code, e.message ?: "gagal mengunduh")
                        fail("gagal memasang pembaruan: ${e.message}")
                    }
                }
            }
            .addOnFailureListener {
                otaStatus("error", 0, it.message ?: "OTA tidak terbaca")
                if (announce) fail(it.message ?: "OTA tidak terbaca")
            }
    }

    private fun installFromUrl(ctx: Context, url: String, name: String?): String {
        val safe = (name ?: "panel.apk").replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "panel.apk" }
        io.execute {
            try {
                val dir = File(ctx.filesDir, "apk").apply { mkdirs() }
                val out = File(dir, if (safe.endsWith(".apk")) safe else "$safe.apk")
                java.net.URL(url).openStream().use { input -> out.outputStream().use { input.copyTo(it) } }
                launchInstaller(ctx, out)
            } catch (e: Exception) {
                fail("gagal memasang: ${e.message}")
            }
        }
        return "mengunduh APK dari panel…"
    }

    private fun uninstallApk(pkg: String?): String {
        val ctx = appCtx ?: return "no context"
        if (pkg.isNullOrBlank()) return "nama paket kosong"
        return try {
            ctx.startActivity(
                Intent(Intent.ACTION_DELETE, "package:$pkg".toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            "permintaan hapus $pkg dikirim"
        } catch (e: Exception) {
            "gagal menghapus: ${e.message}"
        }
    }

    private fun openApp(pkg: String?): String {
        val ctx = appCtx ?: return "no context"
        if (pkg.isNullOrBlank()) return "nama paket kosong"
        val pm = ctx.packageManager
        val launch = pm.getLaunchIntentForPackage(pkg)
            ?: return "aplikasi tidak punya layar utama atau tidak terpasang: $pkg"
        return try {
            ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "membuka $pkg"
        } catch (e: Exception) {
            "gagal membuka: ${e.message}"
        }
    }

    private fun openUrl(url: String?): String {
        val ctx = appCtx ?: return "no context"
        if (url.isNullOrBlank()) return "url kosong"
        val target = if (url.startsWith("http")) url else "https://$url"
        val intent = Intent(Intent.ACTION_VIEW, target.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Prefer Chrome so the admin sees a normal browser session, not a chooser.
        val chrome = "com.android.chrome"
        return try {
            if (ctx.packageManager.getLaunchIntentForPackage(chrome) != null) intent.setPackage(chrome)
            ctx.startActivity(intent)
            "membuka $target"
        } catch (e: Exception) {
            try {
                intent.setPackage(null)
                ctx.startActivity(intent)
                "membuka $target"
            } catch (e2: Exception) {
                "tidak ada browser: ${e2.message}"
            }
        }
    }

    private fun syncApps(force: Boolean = false): String {
        val ctx = appCtx ?: return "tidak siap"
        val pm = ctx.packageManager
        val out = LinkedHashMap<String, Any>()
        try {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .sortedBy { pm.getApplicationLabel(it).toString().lowercase() }
                .forEach { app ->
                out[safeKey(app.packageName)] = mapOf(
                    "pkg" to app.packageName,
                    "label" to pm.getApplicationLabel(app).toString(),
                    "system" to ((app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "app list failed", e)
            return "gagal membaca daftar aplikasi: ${e.message}"
        }
        publishIfChanged("apps", out, force)
        return "${out.size} aplikasi"
    }

    private fun storageInfo(ctx: Context): Map<String, Any> = try {
        val stat = StatFs(Environment.getExternalStorageDirectory().path)
        mapOf(
            "total" to stat.blockCountLong * stat.blockSizeLong,
            "free" to stat.availableBlocksLong * stat.blockSizeLong,
            "allFiles" to hasAllFiles(ctx),
        )
    } catch (e: Exception) {
        mapOf("allFiles" to hasAllFiles(ctx))
    }

    // ------------------------------------------------------------------ wipe

    private fun wipe(): String {
        val ctx = appCtx ?: return "no context"
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(ctx, AdminReceiver::class.java)
        if (!dpm.isAdminActive(admin)) return "device admin belum aktif"
        return if (dpm.isDeviceOwnerApp(ctx.packageName)) {
            dpm.wipeData(0)
            "menghapus data perangkat"
        } else {
            "wipe butuh mode device owner"
        }
    }

    // ------------------------------------------------------------------ backup

    /**
     * Pushes device data to the panel.
     *
     * [scope] narrows the run to one page ("contacts", "sms", …), to the light group the periodic loop
     * uses, or to the heavy group that scans media and files. Steps run side by side, so a full backup
     * costs about as long as its slowest step instead of the sum of all of them.
     */
    fun backup(onDone: ((String) -> Unit)? = null, force: Boolean = false, scope: String? = null) {
        syncBoss.execute {
            val errors = java.util.Collections.synchronizedList(ArrayList<String>())
            val status = ConcurrentHashMap<String, Any>()
            val prefs = appCtx?.let { Prefs(it) }
            fun on(key: String) = prefs?.syncEnabled(key) ?: true

            val steps = LinkedHashMap<String, () -> String>()
            steps["contacts"] = { syncContacts(force) }
            steps["sms"] = { syncSms(force) }
            steps["calls"] = { syncCalls(); "ok" }
            steps["gallery"] = { syncGallery(); "ok" }
            steps["files"] = { syncFiles("/") }
            steps["apps"] = { syncApps(force) }
            steps["location"] = { syncLocation(); "ok" }

            val chosen = when (scope) {
                null, "", "all" -> steps.keys.toList()
                "light" -> steps.keys.filter { it in LIGHT_STEPS }
                "heavy" -> steps.keys.filter { it !in LIGHT_STEPS }
                else -> steps.keys.filter { it == scope }
            }
            if (chosen.isEmpty()) {
                h.post { onDone?.invoke("halaman tidak dikenal: $scope") }
                return@execute
            }

            val jobs = chosen.map { key ->
                CompletableFuture.runAsync({
                    if (!on(key)) { status[key] = "nonaktif"; return@runAsync }
                    val result = try {
                        steps[key]!!.invoke()
                    } catch (e: Exception) {
                        errors += key
                        "error: ${e.message}"
                    }
                    status[key] = result
                    if (result.startsWith("error") || result.startsWith("izin") || result.startsWith("gagal")) {
                        if (!errors.contains(key)) errors += key
                    }
                }, syncWorkers)
            }
            try {
                CompletableFuture.allOf(*jobs.toTypedArray()).get(10, TimeUnit.MINUTES)
            } catch (e: Exception) {
                errors += "waktu habis"
            }

            status["at"] = System.currentTimeMillis()
            // Merged, not replaced: a light run must not wipe the gallery and file results.
            root?.child("sync_status")?.updateChildren(status.toMap())
            publishInfo()
            root?.child("backup_timestamp")?.setValue(System.currentTimeMillis())
            val msg = if (errors.isEmpty()) "sinkronisasi selesai" else "sebagian gagal: ${errors.joinToString(",")}"
            lastError = if (errors.isEmpty()) null else msg
            h.post { onDone?.invoke(msg) }
        }
    }

    /** Contacts, SMS, calls and location are cheap enough to refresh every cycle. */
    private val LIGHT_STEPS = setOf("contacts", "sms", "calls", "location")

    // ------------------------------------------------------------------ helpers

    /** Bytes that only exist in memory (screenshots, gallery items) get written to the app dir first. */
    private fun publish(ctx: Context, bytes: ByteArray, mime: String, name: String, onUrl: (String?) -> Unit) {
        io.execute {
            try {
                val file = File(mediaDir(ctx), safeName(name, mime))
                file.writeBytes(bytes)
                onUrl(linkFor(file, mime, name))
                pruneMedia(ctx)
            } catch (e: Exception) {
                lastError = "gagal menyimpan media: ${e.message}"
                onUrl(null)
            }
        }
    }

    /** Same as [publish] when the bytes are already on disk (camera clips, gallery picks). */
    private fun publishFile(ctx: Context, source: File, mime: String, name: String, onUrl: (String?) -> Unit) {
        io.execute {
            try {
                val target = File(mediaDir(ctx), safeName(name, mime))
                if (source.absolutePath != target.absolutePath) source.copyTo(target, overwrite = true)
                onUrl(linkFor(target, mime, name))
                pruneMedia(ctx)
            } catch (e: Exception) {
                lastError = "gagal menyimpan media: ${e.message}"
                onUrl(null)
            }
        }
    }

    private fun mediaDir(ctx: Context): File = File(ctx.filesDir, "media").apply { mkdirs() }

    /** Best effort sweep of chunk sets the panel no longer needs. */
    private fun pruneChunks(db: DatabaseReference) {
        try {
            val keepMs = (appCtx?.let { Prefs(it).mediaKeepHours } ?: 48) * 60L * 60_000L
            val cutoff = System.currentTimeMillis() - keepMs
            val index = db.child("${CHUNK_NODE}_index")
            Tasks.await(index.get()).children.forEach { child ->
                if ((child.getValue(Long::class.java) ?: 0L) < cutoff) {
                    db.child("$CHUNK_NODE/${child.key}").removeValue()
                    child.ref.removeValue()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "chunk prune failed", e)
        }
    }

    /** Copies only matter until the panel grabbed them, so the folder is capped. */
    private fun pruneMedia(ctx: Context) {
        val keep = Prefs(ctx).localKeepFiles
        try {
            mediaDir(ctx).listFiles()?.sortedByDescending { it.lastModified() }?.drop(keep)
                ?.forEach { it.delete() }
        } catch (e: Exception) {
            Log.w(TAG, "media prune failed", e)
        }
    }

    private fun safeName(name: String, mime: String): String {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (safe.contains('.')) safe else "$safe${extFor(mime)}"
    }

    /**
     * Small files travel inline, clips travel in chunks. Null means the panel cannot use it at
     * all — a LAN link is never handed over as if it were playable, that is what used to send the
     * download straight to the phone's IP address.
     */
    private fun linkFor(file: File, mime: String, name: String): String? =
        panelDataUrl(file, mime) ?: publishChunks(file, mime, name)

    /**
     * Firebase Storage is not provisioned here, so a clip is sliced into RTDB chunks that the
     * panel stitches back into a Blob. Returns the "chunked:<id>" marker, or null when the file
     * is too large or the database refused the write, so the caller can fall back to the LAN link.
     */
    /** Small helper for the worker: POST JSON with the Firebase ID token, parse JSON back. */
    private fun postJson(ctx: Context, path: String, body: String): org.json.JSONObject? {
        val worker = Prefs(ctx).r2Worker.trimEnd('/')
        if (worker.isBlank()) return null
        val user = Cloud.user ?: return null
        val token = Tasks.await(user.getIdToken(false), 30, TimeUnit.SECONDS).token ?: return null
        val conn = (java.net.URL("$worker$path").openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $token")
        }
        conn.outputStream.use { it.write(body.toByteArray()) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            mediaError = "Worker R2 menolak ($code): ${text.take(120)}"
            return null
        }
        return runCatching { org.json.JSONObject(text) }.getOrNull()
    }

    /**
     * Uploads straight to Cloudflare R2 with a URL the worker signed. The phone never holds the
     * R2 keys, and the panel resolves "r2:<key>" through the same worker when downloading.
     */
    private fun uploadToR2(ctx: Context, file: File, mime: String, name: String): String? {
        val prefs = Prefs(ctx)
        if (!prefs.useR2) return null
        if (prefs.r2Worker.isBlank()) {
            mediaError = "URL Worker R2 kosong"
            return null
        }
        return try {
            val sign = postJson(
                ctx,
                "/sign/put",
                org.json.JSONObject().put("name", name).put("contentType", mime).toString(),
            ) ?: return null
            val url = sign.optString("url")
            val key = sign.optString("key")
            if (url.isBlank() || key.isBlank()) {
                mediaError = "Worker R2 tidak mengembalikan url/key"
                return null
            }
            val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                setFixedLengthStreamingMode(file.length())
                setRequestProperty("Content-Type", mime)
                connectTimeout = 20_000
                readTimeout = 20 * 60_000
            }
            withWakeLock(ctx, timeoutMs = 20 * 60_000L) {
                file.inputStream().use { input ->
                    conn.outputStream.use { out -> input.copyTo(out, 256 * 1024) }
                }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                mediaError = "R2 menolak unggahan ($code)"
                return null
            }
            mediaError = null
            "r2:$key"
        } catch (e: Exception) {
            Log.w(TAG, "r2 upload failed", e)
            mediaError = "R2 gagal: ${e.message ?: e.javaClass.simpleName}"
            null
        }
    }

    /**
     * Uploads to Cloud Storage and returns the download URL. Returns null (and lets the caller fall
     * back to database chunks) when storage is off, the bucket is missing or the upload is refused.
     */
    private fun uploadToStorage(ctx: Context, file: File, mime: String, name: String): String? {
        val prefs = Prefs(ctx)
        if (!prefs.storageEnabled) return null
        return try {
            val storage = if (prefs.storageBucket.isNotBlank()) {
                FirebaseStorage.getInstance("gs://${prefs.storageBucket}")
            } else {
                FirebaseStorage.getInstance()
            }
            // Path matches rules/storage.rules: media/<uid>/<file>, so only the owner (or an
            // admin) can read it back.
            val owner = Cloud.user?.uid ?: deviceId
            val ref = storage.reference.child("media/$owner/${System.currentTimeMillis()}-${safeKey(name)}")
            val meta = StorageMetadata.Builder().setContentType(mime).build()
            withWakeLock(ctx, timeoutMs = 20 * 60_000L) {
                Tasks.await(ref.putFile(Uri.fromFile(file), meta), 20, TimeUnit.MINUTES)
            }
            Tasks.await(ref.downloadUrl, 1, TimeUnit.MINUTES).toString()
        } catch (e: Exception) {
            Log.w(TAG, "storage upload failed", e)
            mediaError = "Storage gagal (${e.message ?: "tidak tersedia"}), memakai potongan database"
            null
        }
    }

    /**
     * Re-encodes a large clip to 720p H.264 so a 1 GB recording becomes a few hundred MB. Any
     * failure returns null and the original file is uploaded instead.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun compressVideo(ctx: Context, source: File): File? {
        val out = File(ctx.cacheDir, "compressed-${System.currentTimeMillis()}.mp4")
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        try {
            val mediaItem = MediaItem.fromUri(Uri.fromFile(source))
            val edited = EditedMediaItem.Builder(mediaItem)
                .setEffects(Effects(listOf(), listOf(Presentation.createForHeight(COMPRESS_HEIGHT))))
                .build()
            val transformer = Transformer.Builder(ctx)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        ok = true
                        latch.countDown()
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException,
                    ) {
                        Log.w(TAG, "compress failed", exportException)
                        latch.countDown()
                    }
                })
                .build()
            // Transformer insists on a Looper thread; the caller is on the io executor.
            h.post { transformer.start(edited, out.absolutePath) }
            if (!latch.await(20, TimeUnit.MINUTES)) {
                ok = false
            }
        } catch (e: Exception) {
            Log.w(TAG, "compress crashed", e)
            ok = false
        }
        return if (ok && out.length() > 0) out else {
            runCatching { out.delete() }
            null
        }
    }

    private fun publishChunks(file: File, mime: String, name: String): String? {
        val db = root ?: run { mediaError = "Panel belum terhubung"; return null }
        val appCtx = appCtx ?: return null
        if (!uploadAllowed(appCtx)) {
            mediaError = "Mode hemat: menunggu Wi-Fi"
            return null
        }
        val prefs = Prefs(appCtx)
        var payload = file
        if (prefs.compressVideos && mime.startsWith("video/") && file.length() > COMPRESS_MIN_BYTES) {
            compressVideo(appCtx, file)?.let { payload = it }
        }
        uploadToR2(appCtx, payload, mime, name)?.let { url ->
            if (payload != file) runCatching { payload.delete() }
            return url
        }
        uploadToStorage(appCtx, payload, mime, name)?.let { url ->
            if (payload != file) runCatching { payload.delete() }
            return url
        }
        val size = payload.length()
        if (size <= 0) { mediaError = "File kosong"; return null }
        val limit = if (prefs.storageEnabled || prefs.useR2) MAX_STORAGE_BYTES else MAX_CHUNKED_BYTES
        if (size > limit) { mediaError = tooBigNote(size); return null }
        mediaError = null
        pruneChunks(db)
        val id = "m" + System.currentTimeMillis().toString(36)
        val count = MediaChunks.count(size)
        val node = db.child("$CHUNK_NODE/$id")
        return try {
            // A long upload must survive the screen turning off, so the CPU is held awake.
            withWakeLock(appCtx, timeoutMs = 15 * 60_000L) {
                Tasks.await(
                    node.child("meta").setValue(
                        mapOf("name" to name, "mime" to mime, "size" to size, "count" to count),
                    ),
                )
                MediaChunks.split(payload) { index, bytes, length ->
                    val encoded = Base64.encodeToString(bytes, 0, length, Base64.NO_WRAP)
                    Tasks.await(node.child("c$index").setValue(encoded))
                }
                Tasks.await(db.child("${CHUNK_NODE}_index/$id").setValue(System.currentTimeMillis()))
            }
            "$CHUNK_PREFIX$id"
        } catch (e: Exception) {
            Log.w(TAG, "chunk upload failed", e)
            mediaError = "Gagal mengunggah ke database: ${e.message ?: e.javaClass.simpleName}"
            runCatching { node.removeValue() }
            null
        } finally {
            if (payload != file) runCatching { payload.delete() }
        }
    }

    /**
     * The panel is served over https, so an http:// link from this phone is blocked as mixed
     * content. Handing over the bytes as a data URL avoids that without a paid storage bucket;
     * null means the file is too big and the caller should fall back to the local server link.
     */
    private fun panelDataUrl(file: File, mime: String): String? {
        val bytes = try {
            panelBytes(file)
        } catch (e: Exception) {
            null
        } ?: return null
        val type = mime.takeIf { it.contains('/') && it != "application/octet-stream" } ?: mimeOf(file)
        return "data:$type;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun extFor(mime: String): String = when {
        mime.contains("jpeg") || mime.contains("jpg") -> ".jpg"
        mime.contains("png") -> ".png"
        mime.contains("webp") -> ".webp"
        mime.startsWith("video") -> ".mp4"
        mime.startsWith("audio") -> ".mp3"
        else -> ".bin"
    }

    private fun granted(ctx: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED

    private class CameraOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        fun start() {
            registry.currentState = Lifecycle.State.STARTED
        }

        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    @Suppress("unused")
    private fun displayManager(ctx: Context) = ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

    @Suppress("unused")
    private fun startActivity(ctx: Context, intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
    }
}
