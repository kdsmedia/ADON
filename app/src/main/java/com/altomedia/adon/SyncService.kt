package com.altomedia.adon

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat

/**
 * Keeps this phone linked to the panel after the app is closed: the Firebase command listener stays
 * alive and a full backup runs every few minutes. Started once the user signs in.
 */
class SyncService : Service(), RelayHost, VideoSink {

    companion object {
        @Volatile var instance: SyncService? = null
            private set

        /** Relay state while this service, not the accessibility service, owns the socket. */
        @Volatile var relayState: String = "off"
        @Volatile var relayError: String? = null

        private const val CHANNEL = "adon-sync"
        private const val NOTIF_ID = 1201
        private const val SYNC_MS = 5 * 60_000L
        private const val START_GRACE_MS = 15_000L

        fun start(ctx: Context) {
            val intent = Intent(ctx, SyncService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent)
                else ctx.startService(intent)
            } catch (_: Exception) {
                // Android 12+ refuses a foreground start from the background; the app retries on
                // the next launch, and BootReceiver covers a restart.
            }
        }

        fun stop(ctx: Context) {
            try {
                ctx.stopService(Intent(ctx, SyncService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    private var relay: RelayClient? = null
    private var consentAsked = false
    private var lastConsentAsk = 0L

    /** The panel asks for a stream; without the accessibility service this is all we can drive. */
    fun startRelay() {
        if (relay != null) return
        if (Cloud.user == null) return
        relay = RelayClient(this, Prefs(this)).also { it.start() }
    }

    fun stopRelay() {
        relay?.stop()
        relay = null
        relayState = "off"
    }

    /** The accessibility service owns the relay while it runs; only heal here when it is absent. */
    fun restartRelay() {
        if (RemoteService.instance != null) return
        stopRelay()
        startRelay()
    }

    fun ensureRelay() {
        if (RemoteService.instance != null) return
        if (relay == null) startRelay()
    }

    fun relayViewer(): Viewer? = relay

    override fun onRelayOpen(c: Viewer) {
        relayState = "on"
        relayError = null
        c.send(info())
    }

    override fun onRelayClosed(c: Viewer) {
        relayState = "off"
        updateCapture()
    }

    override fun onRelayText(c: Viewer, msg: String) {
        val rm = RemoteService.instance
        if (rm != null) {
            rm.handleText(c, msg)
            return
        }
        if (msg.isEmpty()) return
        if (msg[0] == '{') return
        val arg = if (msg.length > 2) msg.substring(2) else ""
        when (msg[0]) {
            'V' -> {
                val p = arg.split(',').map { it.trim().toIntOrNull() ?: 0 }
                c.liveWidth = p.getOrElse(0) { 0 }.coerceIn(0, 1440)
                c.kbps = p.getOrElse(1) { 2000 }.coerceIn(200, 20000)
                c.fps = p.getOrElse(2) { 30 }.coerceIn(5, 60)
                if (c.liveWidth > 0) consentAsked = false
                updateCapture()
            }
            'i' -> c.send(info())
            'p' -> c.send("{\"t\":\"pong\"}")
            else -> c.send(DeviceInfo.toJson(mapOf(
                "t" to "err",
                "m" to "Aksesibilitas ADON belum aktif di HP, perintah sentuh tidak bisa dijalankan",
            )))
        }
    }

    private fun liveViewers(): List<Viewer> {
        val list = ArrayList<Viewer>(2)
        relay?.let { list.add(it) }
        RemoteService.instance?.localViewers()?.let { list.addAll(it) }
        return list.filter { it.liveWidth > 0 }
    }

    private var lastWantW = 0
    private var graceStop: Runnable? = null

    fun updateCapture() {
        val best = liveViewers().maxByOrNull { it.liveWidth }
        val cs = CaptureService.instance
        if (best != null) {
            lastWantW = best.liveWidth
            graceStop?.let { h.removeCallbacks(it) }
            graceStop = null
            if (cs != null) cs.setStream(best.liveWidth, best.kbps, best.fps)
            else if (!consentAsked) {
                consentAsked = true
                askConsent()
            }
            return
        }
        if (cs == null) return
        if (lastWantW <= 0) {
            cs.setStream(0, 2000, 30)
            return
        }
        graceStop?.let { h.removeCallbacks(it) }
        val r = Runnable {
            if (liveViewers().isEmpty()) {
                lastWantW = 0
                CaptureService.instance?.setStream(0, 2000, 30)
            }
        }
        graceStop = r
        h.postDelayed(r, 60_000)
    }

    private fun askConsent() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastConsentAsk < 15_000) return
        lastConsentAsk = now
        val intent = Intent(this, ProjectionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            this, 9, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                    NotificationChannel("adon_consent", "Izin siaran layar", NotificationManager.IMPORTANCE_HIGH)
                        .apply { setSound(null, null) },
                )
            }
            val n = NotificationCompat.Builder(this, "adon_consent")
                .setSmallIcon(R.drawable.ic_cast)
                .setContentTitle("Izinkan siaran layar")
                .setContentText("Ketuk untuk menyetujui siaran layar dari panel")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            val manager = androidx.core.app.NotificationManagerCompat.from(this)
            if (manager.areNotificationsEnabled()) manager.notify(9, n)
        } catch (e: Exception) {
        }
    }

    fun info(): String {
        RemoteService.instance?.let { return it.info() }
        return DeviceInfo.json(
            this,
            mapOf(
                "clients" to 1,
                "capture" to if (CaptureService.instance != null) "H.264 video" else "butuh aksesibilitas",
                "video" to (CaptureService.instance != null),
                "mirror" to false,
                "touch" to false,
                "relay" to relayState,
                "ver" to (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }),
            ),
        )
    }

    override fun broadcastVideo(msg: ByteArray, key: Boolean) {
        relay?.queueVideo(msg, key, false)
    }

    override fun broadcastConfig(msg: ByteArray) {
        relay?.queueVideo(msg, false, true)
    }

    override fun broadcastJpeg(msg: ByteArray) {
        relay?.sendBin(msg)
    }

    private val h = Handler(Looper.getMainLooper())
    private val sync = object : Runnable {
        override fun run() {
            Bridge.backup()
            h.postDelayed(this, SYNC_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "ADON", NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                    description = getString(R.string.sync_channel_desc)
                },
            )
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_sync)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.sync_running))
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        startForeground(NOTIF_ID, n)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Cloud.user == null) {
            // Firebase may still be restoring the saved session right after boot.
            h.postDelayed({
                if (Cloud.user == null) stopSelf() else begin()
            }, START_GRACE_MS)
        } else {
            begin()
        }
        return START_STICKY
    }

    private fun begin() {
        instance = this
        Bridge.start(this)
        // The relay lives here so projection keeps working with the app closed and even when the
        // accessibility service is not enabled. It hands over while that service is running.
        if (RemoteService.instance == null) startRelay()
        Bridge.backup()
        h.removeCallbacks(sync)
        h.postDelayed(sync, SYNC_MS)
    }

    override fun onDestroy() {
        instance = null
        stopRelay()
        h.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
