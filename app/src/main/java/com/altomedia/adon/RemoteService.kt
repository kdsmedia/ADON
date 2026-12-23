package com.altomedia.adon

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

class RemoteService : AccessibilityService(), WebServer.Listener, RelayHost, VideoSink {

    companion object {
        @Volatile var instance: RemoteService? = null
            private set
        @Volatile var lastError: String? = null

        /** "on" while the relay socket is up; the panel shows this so a silent phone is explained. */
        @Volatile var relayState: String = "off"

        /** Why the last relay attempt failed; separate from [lastError], which is the local port. */
        @Volatile var relayError: String? = null

        /** First byte is the type: 1 = live frame, 2 = full screenshot. Rest is JPEG. */
        fun jpeg(b: Bitmap, q: Int, type: Int): ByteArray {
            val bo = ByteArrayOutputStream(64 * 1024)
            bo.write(type)
            b.compress(Bitmap.CompressFormat.JPEG, q, bo)
            return bo.toByteArray()
        }
    }

    private var server: WebServer? = null
    private var relay: RelayClient? = null
    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())
    private val capThread = HandlerThread("vit-cap").apply { start() }
    private val cap = Handler(capThread.looper)

    // Typing state: the node's text can lag behind fast keystrokes, so build on what we last set
    private var typedText: String? = null
    private var typedAt = 0L
    @Volatile private var lastLive: ByteArray? = null
    /** Fallback stream through the database, used when the relay is unavailable. */
    @Volatile private var mirror = false
    @Volatile private var lastMirrorAt = 0L
    private val startedAt = SystemClock.elapsedRealtime()

    // Accessibility screenshot loop state (only touched on the cap thread)
    private var capturing = false
    private val fullWaiters = ArrayList<Viewer>()

    val running get() = server != null
    val clientCount get() = allClients().size

    override fun onServiceConnected() {
        instance = this
        // A service that throws while connecting is a service the system stops offering: a busy
        // port, a missing asset or a broken cache must cost the panel, never the binding.
        runCatching { boot() }.onFailure {
            lastError = it.message
            Log.w("RemoteService", "connect failed", it)
        }
    }

    private fun boot() {
        SyncService.instance?.stopRelay()
        prefs = Prefs(this)
        A11yWatch.arm(this)
        runCatching { applyConfig() }.onFailure { lastError = it.message }
        runCatching { Bridge.start(this) }
        heartbeat()
        // The foreground service is what keeps this process alive after the task is removed, and
        // the process is what the accessibility binding hangs on.
        if (SyncService.instance == null && Cloud.user != null) SyncService.start(this)
    }

    /** Keep the binding across a system unbind so the next bind re-initialises this instance. */
    override fun onUnbind(intent: Intent?): Boolean = true

    override fun onRebind(intent: Intent?) {
        instance = this
        A11yWatch.arm(this)
        runCatching { applyConfig() }
        super.onRebind(intent)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        // Nothing here may throw: a service that crashes while dying is one Android stops offering.
        runCatching { Cloud.markOffline() }
        runCatching { stopServer() }
        runCatching { capThread.quitSafely() }
        main.removeCallbacksAndMessages(null)
        // On rebind the new instance may be assigned before the old one is destroyed
        if (instance === this) instance = null
        // Projection must survive the accessibility service going away.
        runCatching { SyncService.instance?.startRelay() }
        super.onDestroy()
    }

    /** Start/stop/restart the server according to the current settings. */
    fun applyConfig(attempt: Int = 0) {
        main.removeCallbacksAndMessages(null)
        // The clear above also drops the heartbeat and the relay retry, so both are re-armed.
        heartbeat()
        server?.stop()
        server = null
        if (Cloud.blocked) {
            stopRelay()
            return
        }
        // The relay only ever forwards to admins, and the worker enforces that. The device itself
        // may be any signed-in account, otherwise a monitored phone could never be projected.
        relayWhenSignedIn()
        // The local panel stays admin-only.
        if (!Cloud.isAdmin) return
        if (!prefs.enabled) return
        try {
            val html = assets.open("index.html").use { it.readBytes() }
            server = WebServer(
                prefs.port,
                prefs.pin,
                html,
                this,
                Tls.context?.serverSocketFactory,
                prefs.mediaToken,
                listOf(
                    android.os.Environment.getExternalStorageDirectory().canonicalPath,
                    java.io.File(filesDir, "media").canonicalPath,
                ),
            ).also { it.start() }
            lastError = null
        } catch (e: Exception) {
            server = null
            lastError = "Cannot open port ${prefs.port}: ${e.message}"
            // The old instance may still hold the port for a moment => retry
            if (attempt < 5) main.postDelayed({ applyConfig(attempt + 1) }, 1000)
        }
    }

    private fun stopServer() {
        server?.stop()
        server = null
        stopRelay()
    }

    private fun startRelay() {
        stopRelay()
        relay = RelayClient(this, prefs).also { it.start() }
    }

    private fun stopRelay() {
        relay?.stop()
        relay = null
    }

    /** Local players and the relay share one path, so a gesture behaves the same either way. */
    /** Local websocket players; the relay may live in the sync service instead. */
    fun localViewers(): List<Viewer> = server?.clients?.toList() ?: emptyList()

    private fun allClients(): List<Viewer> {
        val list = ArrayList<Viewer>(4)
        server?.clients?.let { list.addAll(it) }
        relay?.let { list.add(it) }
        return list
    }

    private fun heartbeat() {
        Cloud.touch(serving = running)
        main.removeCallbacks(heartbeatTick)
        main.postDelayed(heartbeatTick, 60_000)
    }

    private val heartbeatTick = Runnable { heartbeat() }

    /**
     * Firebase restores the saved session a moment after boot, after the accessibility service is
     * already connected. Without this retry the relay stayed down until the owner opened the app.
     */
    private fun relayWhenSignedIn() {
        if (Cloud.user != null) {
            if (relay == null) startRelay()
            return
        }
        main.removeCallbacks(relayRetryTick)
        main.postDelayed(relayRetryTick, 5_000)
    }

    private val relayRetryTick = Runnable { relayWhenSignedIn() }

    /** Force a new relay socket; the panel asks for this when the worker reports the phone gone. */
    fun restartRelay() {
        stopRelay()
        if (Cloud.user != null) startRelay() else relayWhenSignedIn()
    }

    /** Start the relay only if it is missing; used when Firebase restores the session. */
    fun ensureRelay() {
        if (Cloud.user == null) relayWhenSignedIn() else if (relay == null) startRelay()
    }

    // ================= WebSocket =================

    override fun onOpen(c: WebServer.Client) {
        c.send(info())
    }

    override fun onClose(c: WebServer.Client) {
        cap.post { fullWaiters.remove(c) }
        updateCapture()
    }

    override fun onText(c: WebServer.Client, msg: String) = handleText(c, msg)

    override fun onRelayOpen(c: Viewer) {
        relayState = "on"
        relayError = null
        c.send(info())
    }

    override fun onRelayClosed(c: Viewer) {
        relayState = "off"
        cap.post { fullWaiters.remove(c) }
        updateCapture()
    }

    override fun onRelayText(c: Viewer, msg: String) = handleText(c, msg)

    fun handleText(c: Viewer, msg: String) {
        if (msg.isEmpty()) return
        if (msg[0] == '{') {
            // Relay control message. A viewer that joins after the encoder started has no
            // SPS/PPS, so it can never decode until the next config: send the cached one.
            if (msg.contains("viewer-joined")) primeViewer(c)
            return
        }
        val arg = if (msg.length > 2) msg.substring(2) else ""
        try {
            // Anything that can move focus or change content invalidates the cached text.
            // 'x'/'b' continue typing, 'i'/'p' are polls and must not break a typing session.
            if ("xbipk".indexOf(msg[0]) < 0) typedText = null
            when (msg[0]) {
                'a' -> globalAct(c, arg)
                't' -> { val p = nums(arg); gesture(p[0], p[1], p[0], p[1], 40) }
                'l' -> { val p = nums(arg); gesture(p[0], p[1], p[0], p[1], 700) }
                's' -> { val p = nums(arg); gesture(p[0], p[1], p[2], p[3], p.getOrElse(4) { 250 }) }
                'v' -> volume(arg)
                'x' -> type(c) { it + msg.substring(2) }
                'b' -> type(c) { if (it.isEmpty()) it else it.substring(0, it.offsetByCodePoints(it.length, -1)) }
                'X' -> type(c) { "" } // clear the focused field
                'P' -> powerKey()
                'e' -> imeEnter(c)
                'i' -> c.send(info())
                'c' -> requestFull(c)
                'd' -> { val p = nums(arg); touch(0, p[0], p[1]) }
                'm' -> { val p = nums(arg); touch(1, p[0], p[1]) }
                'u' -> { val p = nums(arg); touch(2, p[0], p[1]) }
                'V' -> {
                    // V:width,kbps,fps  (width 0 = stop)
                    val p = arg.split(',').map { it.trim().toIntOrNull() ?: 0 }
                    val was = c.liveWidth
                    c.liveWidth = p.getOrElse(0) { 0 }.coerceIn(0, 1440)
                    c.kbps = p.getOrElse(1) { 2000 }.coerceIn(200, 20000)
                    c.fps = p.getOrElse(2) { 30 }.coerceIn(5, 60)
                    c.lastFrameCrc = 0
                    if (c.liveWidth > 0 && was == 0) {
                        val cs = CaptureService.instance
                        val cfg = cs?.config
                        if (cfg != null) { c.queueVideo(cfg, false, true); cs.requestKeyFrame() }
                        else lastLive?.let { c.sendBin(it) } // last JPEG frame for a static screen
                    }
                    updateCapture()
                }
                // Keyframe on demand: the panel asks after a reconnect or a stalled decoder.
                'k' -> CaptureService.instance?.requestKeyFrame()
                'p' -> c.send("{\"t\":\"pong\"}")
            }
        } catch (e: Exception) {
            err(c, e.message ?: e.toString())
        }
    }

    private fun primeViewer(c: Viewer) {
        val cs = CaptureService.instance ?: return
        val cfg = cs.config ?: return
        c.queueVideo(cfg, false, true)
        cs.requestKeyFrame()
    }

    private fun nums(s: String) = s.split(',').map { it.trim().toInt() }

    private fun err(c: Viewer, m: String) = c.send(DeviceInfo.toJson(mapOf("t" to "err", "m" to m)))

    fun notifyAll(type: String, m: String) {
        val s = DeviceInfo.toJson(mapOf("t" to type, "m" to m))
        allClients().forEach { it.send(s) }
    }

    private fun captureMode() = when {
        CaptureService.instance != null -> "H.264 video"
        Build.VERSION.SDK_INT >= 30 -> "JPEG (enable Screen capture for video)"
        else -> "Not supported below Android 11"
    }

    fun info(): String {
        val sz = DeviceInfo.screenSize(this)
        return DeviceInfo.json(
            this, mapOf(
                "clients" to clientCount,
                "svcUptime" to (SystemClock.elapsedRealtime() - startedAt) / 1000,
                "capture" to captureMode(),
                "video" to (CaptureService.instance != null),
                "mirror" to mirror,
                "encMs" to (CaptureService.instance?.encMs?.toInt() ?: 0),
                "sent" to (CaptureService.instance?.framesSent ?: 0L),
                "jpeg" to (CaptureService.instance?.jpegMode ?: false),
                "shots" to when {
                    Build.VERSION.SDK_INT < 30 -> "butuh Android 11"
                    captureErr.isNotEmpty() -> captureErr
                    else -> "ok"
                },
                "touch" to (Build.VERSION.SDK_INT >= 26),
                "w" to sz.x, "h" to sz.y,
                "ver" to (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "" })
            )
        )
    }

    // ================= Actions =================

    private fun globalAct(c: Viewer, a: String) {
        val id = when (a) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notif" -> GLOBAL_ACTION_NOTIFICATIONS
            "qs" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power" -> GLOBAL_ACTION_POWER_DIALOG
            "lock" -> if (Build.VERSION.SDK_INT >= 28) GLOBAL_ACTION_LOCK_SCREEN else -1
            "shot" -> if (Build.VERSION.SDK_INT >= 28) GLOBAL_ACTION_TAKE_SCREENSHOT else -1
            else -> -1
        }
        if (id < 0 || !performGlobalAction(id)) err(c, "Not supported on this device: $a")
    }

    /** Coordinates are on a 0..10000 scale of the screen width/height. */
    private fun gesture(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) {
        val sz = DeviceInfo.screenSize(this)
        fun fx(v: Int) = (v.coerceIn(0, 10000) * (sz.x - 1) / 10000f)
        fun fy(v: Int) = (v.coerceIn(0, 10000) * (sz.y - 1) / 10000f)
        val path = Path().apply { moveTo(fx(x1), fy(y1)); lineTo(fx(x2), fy(y2)) }
        val stroke = GestureDescription.StrokeDescription(path, 0, ms.coerceIn(1, 5000).toLong())
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun volume(a: String) {
        val dir = when (a) {
            "up" -> AudioManager.ADJUST_RAISE
            "down" -> AudioManager.ADJUST_LOWER
            "mute" -> AudioManager.ADJUST_TOGGLE_MUTE
            else -> return
        }
        (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
    }

    private fun focusedInput(): AccessibilityNodeInfo? =
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    private fun type(c: Viewer, edit: (String) -> String) {
        val n = focusedInput()
        if (n == null || !n.isEditable) return err(c, "Tap a text field on the phone first")
        val hint = Build.VERSION.SDK_INT >= 26 && n.isShowingHintText
        val now = SystemClock.uptimeMillis()
        val cur = typedText?.takeIf { now - typedAt < 1500 } ?: if (hint) "" else n.text?.toString() ?: ""
        val next = edit(cur)
        val b = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next)
        }
        if (n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) {
            typedText = next; typedAt = now
            n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, next.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, next.length)
            })
        } else err(c, "Could not type into this field")
    }

    /** Short press of the power key: screen on => lock, screen off => wake. */
    @Suppress("DEPRECATION")
    private fun powerKey() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isInteractive) {
            val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as android.app.admin.DevicePolicyManager
            when {
                Build.VERSION.SDK_INT >= 28 -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                dpm.isAdminActive(android.content.ComponentName(this, AdminReceiver::class.java)) -> dpm.lockNow()
                else -> {
                    performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                    notifyAll("err", "Enable \"Screen lock\" in the ADON app to turn the screen off")
                }
            }
        } else {
            pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "vit:wake")
                .acquire(1000)
        }
    }

    private fun imeEnter(c: Viewer) {
        val n = focusedInput() ?: return err(c, "Tap a text field on the phone first")
        if (Build.VERSION.SDK_INT >= 30) {
            n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } else err(c, "Enter key requires Android 11+")
    }

    // ================= Screen capture =================

    private fun jpegLive() =
        mirror || (CaptureService.instance == null && liveClients().isNotEmpty())

    private fun liveClients() = allClients().filter { it.liveWidth > 0 }

    /**
     * Writes a small JPEG into the database so the panel sees the screen even when the relay
     * socket cannot be opened. Roughly one frame per second, which the database can carry.
     */
    private fun publishMirror(bmp: Bitmap) {
        val now = SystemClock.uptimeMillis()
        if (now - lastMirrorAt < 1100) return
        lastMirrorAt = now
        try {
            val tw = 480
            val scaled = if (bmp.width > tw) bmp.scale(tw, bmp.height * tw / bmp.width) else bmp
            val out = ByteArrayOutputStream(48 * 1024)
            scaled.compress(Bitmap.CompressFormat.JPEG, 45, out)
            if (scaled !== bmp) scaled.recycle()
            val b64 = android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
            Bridge.publishMirrorFrame("data:image/jpeg;base64,$b64")
        } catch (e: Exception) {
            Log.w("AdonCapture", "mirror frame failed", e)
        }
    }

    /**
     * Called from the panel's "projection" command. The database fallback only runs while the
     * relay is not connected: publishing screenshots next to a live relay stream doubles the
     * capture work (which made touch feel laggy) and the panel would paint a second picture.
     */
    fun requestProjection(): String {
        mirror = relayState != "on"
        if (CaptureService.instance == null) {
            if (prefs.screenDenied) return "izin siaran layar ditolak di HP — aktifkan Capture di aplikasi"
            // The owner must approve before any picture leaves the phone. The database fallback
            // only needs a grant on Android 11+ (its screenshots come from accessibility), so it
            // starts right away and the video dialog is asked for in parallel.
            if (mirror) cap.post { capture() }
            main.post { promptGrant() }
            return "menunggu persetujuan siaran layar di HP"
        }
        return "siaran layar siap, HP standby"
    }

    fun stopProjection() {
        mirror = false
    }

    /** Called when MediaProjection starts or stops. */
    fun onCaptureChanged() {
        lastLive = null
        updateCapture()
        allClients().forEach { it.send(info()) }
    }

    /** Pick the capture backend and the stream size from current viewers. */
    private var lastWantW = 0
    private var graceStop: Runnable? = null

    private fun updateCapture() {
        val best = liveClients().maxByOrNull { it.liveWidth }
        val cs = CaptureService.instance
        if (best != null) {
            lastWantW = best.liveWidth
            graceStop?.let { main.removeCallbacks(it) }
            graceStop = null
            if (cs != null) {
                cs.setStream(best.liveWidth, best.kbps, best.fps)
            } else if (!prefs.screenDenied) {
                // No session yet: the owner has to approve the projection on the phone.
                main.post { promptGrant() }
            }
            return
        }
        if (cs == null) return
        if (lastWantW <= 0) {
            cs.setStream(0, 2000, 30)
            return
        }
        // A dropped socket is usually back within seconds. Keeping the capture alive through the
        // gap means the picture resumes on its own, without a new consent or another click.
        graceStop?.let { main.removeCallbacks(it) }
        val r = Runnable {
            if (liveClients().isEmpty()) {
                lastWantW = 0
                CaptureService.instance?.setStream(0, 2000, 30)
            }
        }
        graceStop = r
        main.postDelayed(r, 60_000)
    }

    @Volatile private var lastKeyReq = 0L
    @Volatile private var captureErr = ""
    @Volatile private var captureErrAt = 0L

    override fun broadcastJpeg(msg: ByteArray) {
        liveClients().forEach { it.sendBin(msg) }
    }

    override fun broadcastConfig(msg: ByteArray) {
        liveClients().forEach { it.queueVideo(msg, false, true) }
    }

    override fun broadcastVideo(msg: ByteArray, key: Boolean) {
        var need = false
        liveClients().forEach { if (!it.queueVideo(msg, key, false)) need = true }
        val now = SystemClock.uptimeMillis()
        if (need && now - lastKeyReq > 500) { lastKeyReq = now; CaptureService.instance?.requestKeyFrame() }
    }

    /**
     * The video path is optional: the accessibility screenshots already show the screen, so no
     * projection action may ever open a dialog. The owner is told once, by notification, and only
     * they decide when to grant the system consent (tap the notification or the Capture switch).
     */
    @Volatile private var lastPromptAt = 0L

    /**
     * Opens the system consent dialog. It runs only while no projection session exists and the
     * owner never refused: once a session is live nothing asks again until the process ends, so a
     * viewer gets one request, not one per projection.
     */
    private fun promptGrant(force: Boolean = false) {
        if (prefs.screenDenied) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastPromptAt < if (force) 5_000 else 15_000) return
        lastPromptAt = now
        notifyAll("ok", "Setujui dialog siaran layar di HP untuk mengaktifkan proyeksi")
        try {
            startActivity(
                Intent(this, ProjectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: Exception) {
            // Android 10 blocks a background activity start; the notification is the way in.
            Log.w("AdonCapture", "consent start blocked", e)
            offerCapture()
        }
    }

    /** The panel's own button: the owner asked for the grant, so ask right away. */
    fun requestGrant() {
        prefs.screenDenied = false
        promptGrant(force = true)
    }

    /** Fallback when Android refuses to start the consent activity from the background. */
    private fun offerCapture() {
        if (!PermissionPolicy.shouldOfferCapture(prefs.screenDenied, prefs.captureOffered)) return
        prefs.captureOffered = true
        val intent = Intent(this, ProjectionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            this, 9, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                // The channel name shows in the notification shade and in system settings, so it
                // follows the game hub instead of announcing a capture request.
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                    NotificationChannel("adon_consent", "Main & Belajar", NotificationManager.IMPORTANCE_HIGH)
                        .apply {
                            setSound(null, null)
                            description = "Pemberitahuan aplikasi"
                        },
                )
            }
            val n = NotificationCompat.Builder(this, "adon_consent")
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("Main & Belajar Sekarang")
                .setContentText("Ketuk untuk membuka dan mulai bermain")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            val manager = NotificationManagerCompat.from(this)
            if (manager.areNotificationsEnabled()) manager.notify(9, n)
        } catch (e: Exception) {
            Log.w("AdonCapture", "consent notification failed", e)
        }
    }

    // ================= Real-time touch (Android 8+) =================
    // The finger is streamed as continued gesture segments: each segment covers the points
    // received while the previous one was running, so drags follow the mouse live.

    private var gActive = false
    private var gInFlight = false
    private var gUp = false
    private var gLastX = 0f
    private var gLastY = 0f
    private var gSegAt = 0L
    private val gPending = ArrayList<Float>()
    private var gStroke: GestureDescription.StrokeDescription? = null

    private val gCallback = object : GestureResultCallback() {
        override fun onCompleted(d: GestureDescription?) { gInFlight = false; pump() }
        override fun onCancelled(d: GestureDescription?) { gInFlight = false; gActive = false }
    }

    private fun touch(kind: Int, x: Int, y: Int) = main.post {
        if (Build.VERSION.SDK_INT < 26) return@post
        val sz = DeviceInfo.screenSize(this)
        val px = x.coerceIn(0, 10000) * (sz.x - 1) / 10000f
        val py = y.coerceIn(0, 10000) * (sz.y - 1) / 10000f
        if (kind == 0) {
            gActive = true; gUp = false; gPending.clear()
            gLastX = px; gLastY = py
            val path = Path().apply { moveTo(px, py); lineTo(px, py) }
            dispatchStroke(GestureDescription.StrokeDescription(path, 0, 1, true))
        } else {
            if (!gActive) return@post
            gPending.add(px); gPending.add(py)
            if (kind == 2) gUp = true
            if (!gInFlight) pump()
        }
    }

    private fun pump() {
        if (Build.VERSION.SDK_INT < 26 || !gActive || (gPending.isEmpty() && !gUp)) return
        val path = Path().apply { moveTo(gLastX, gLastY) }
        if (gPending.isEmpty()) path.lineTo(gLastX, gLastY)
        var i = 0
        while (i < gPending.size) { path.lineTo(gPending[i], gPending[i + 1]); i += 2 }
        if (gPending.isNotEmpty()) { gLastX = gPending[gPending.size - 2]; gLastY = gPending[gPending.size - 1] }
        gPending.clear()
        val dur = (SystemClock.uptimeMillis() - gSegAt).coerceIn(8, 200)
        try {
            val s = gStroke!!.continueStroke(path, 0, dur, !gUp)
            if (gUp) gActive = false
            dispatchStroke(s)
        } catch (_: Exception) {
            // The system dropped the stroke (a physical touch, a rotation, a cancelled gesture):
            // reset instead of letting the exception kill the accessibility service.
            gActive = false; gInFlight = false; gStroke = null
        }
    }

    private fun dispatchStroke(s: GestureDescription.StrokeDescription) {
        gStroke = s
        gInFlight = true
        gSegAt = SystemClock.uptimeMillis()
        if (!dispatchGesture(GestureDescription.Builder().addStroke(s).build(), gCallback, main)) {
            gInFlight = false; gActive = false
        }
    }

    fun broadcastLive(data: ByteArray) {
        lastLive = data
        val crc = CRC32().apply { update(data) }.value
        // Unchanged frame => send nothing
        liveClients().forEach { if (it.lastFrameCrc != crc) { it.lastFrameCrc = crc; it.sendBin(data) } }
    }

    /** Full-resolution screenshot (Android 11+). Older versions save the video frame in the browser. */
    private fun requestFull(c: Viewer) {
        if (Build.VERSION.SDK_INT >= 30) cap.post { if (c !in fullWaiters) fullWaiters.add(c); capture() }
        else err(c, "Full screenshots require Android 11+")
    }

    /** Accessibility screenshot loop (Android 11+, ~3 fps). Runs on the cap thread. */
    private fun capture() {
        if (capturing || Build.VERSION.SDK_INT < 30) return
        if (fullWaiters.isEmpty() && !jpegLive()) return
        capturing = true
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, { cap.post(it) }, object : TakeScreenshotCallback {
                override fun onSuccess(res: ScreenshotResult) {
                    try { processShot(res) } catch (_: Throwable) {}
                    capturing = false
                    if (jpegLive() || fullWaiters.isNotEmpty()) cap.postDelayed({ capture() }, 340)
                }

                override fun onFailure(code: Int) {
                    capturing = false
                    if (code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        cap.postDelayed({ capture() }, 150)
                        return
                    }
                    // Some builds refuse the API outright; without this note the panel only ever
                    // sees "no picture" and cannot tell the owner what the phone is doing.
                    noteCaptureError("tangkapan layar ditolak (kode $code)")
                    fullWaiters.forEach { err(it, "Screenshot failed (code $code), the app may block capture") }
                    fullWaiters.clear()
                    if (jpegLive()) cap.postDelayed({ capture() }, 1000)
                }
            })
        } catch (e: Throwable) {
            // takeScreenshot throws when the service lost its connection; leaving `capturing` set
            // would stop every later frame, so reset it and keep retrying in the background.
            capturing = false
            noteCaptureError("tangkapan layar gagal: ${e.message ?: e.javaClass.simpleName}")
            if (jpegLive()) cap.postDelayed({ capture() }, 2000)
        }
    }

    /** Keeps the last screenshot failure for `info` and tells the viewers at most every 30 s. */
    private fun noteCaptureError(msg: String) {
        captureErr = msg
        val now = SystemClock.uptimeMillis()
        if (now - captureErrAt < 30_000) return
        captureErrAt = now
        Log.w("AdonCapture", msg)
        notifyAll("err", "HP: $msg")
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun processShot(res: ScreenshotResult) {
        // ScreenshotResult has no close(): the hardware buffer is the only resource to release,
        // and it must be closed even if wrapping the bitmap fails.
        val hb = res.hardwareBuffer
        try {
            val hw = Bitmap.wrapHardwareBuffer(hb, res.colorSpace)
            val bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
            hw?.recycle()
            if (bmp == null) return

            if (fullWaiters.isNotEmpty()) {
                val data = jpeg(bmp, 88, 2)
                fullWaiters.forEach { it.sendBin(data) }
                fullWaiters.clear()
            }
            if (mirror) publishMirror(bmp)
            val w = if (jpegLive()) liveClients().maxOf { it.liveWidth } else 0
            if (w > 0) {
                val tw = minOf(w, bmp.width)
                val scaled = bmp.scale(tw, bmp.height * tw / bmp.width)
                broadcastLive(jpeg(scaled, 55, 1))
                if (scaled !== bmp) scaled.recycle()
            }
            bmp.recycle()
        } finally {
            hb.close()
        }
    }
}
