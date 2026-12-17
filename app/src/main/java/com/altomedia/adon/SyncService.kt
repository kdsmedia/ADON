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
class SyncService : Service() {

    companion object {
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
        Bridge.start(this)
        Bridge.backup()
        h.removeCallbacks(sync)
        h.postDelayed(sync, SYNC_MS)
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
