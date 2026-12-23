package com.altomedia.adon

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * The switch belongs to the owner, the binding belongs to the system. A reboot, a low memory kill or
 * a battery manager that puts the app to sleep leaves the switch on with nothing bound, and the
 * phone goes quiet until somebody opens the app again.
 *
 * This alarm is the phone's own check. It wakes the process (which is what lets the system bind the
 * service again), re-arms the foreground service so the process stays alive long enough to be bound,
 * and — when only the owner can bring it back — says so in one tap instead of staying silent.
 */
object A11yWatch {

    const val ACTION = "com.altomedia.adon.A11Y_WATCH"

    private const val EVERY_MS = 15 * 60_000L
    private const val BIND_GRACE_MS = 8_000L
    private const val REQUEST = 4201
    private const val CHANNEL = "adon-a11y"
    private const val NOTIF_ID = 1202

    /** True when the switch is on but nothing is bound: no code can undo that, only the owner. */
    fun needsOwner(enabled: Boolean, connected: Boolean): Boolean = enabled && !connected

    fun arm(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        runCatching {
            am.setInexactRepeating(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + EVERY_MS,
                EVERY_MS,
                pending(ctx),
            )
        }.onFailure { Log.w(TAG, "cannot arm the watch", it) }
    }

    fun cancel(ctx: Context) {
        runCatching { ctx.getSystemService(AlarmManager::class.java)?.cancel(pending(ctx)) }
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
    }

    /** Runs even when the app was killed, which is exactly when the phone needs it. */
    fun check(ctx: Context, done: () -> Unit = {}) {
        if (!A11y.enabled(ctx)) {
            cancel(ctx)
            done()
            return
        }
        if (A11y.connected()) {
            done()
            return
        }
        val signedIn = Cloud.user != null
        // The foreground service holds the process open so the system can bind into it again.
        if (signedIn) runCatching { SyncService.start(ctx) }
        // One grace, not a loop: a receiver that lingers past ten seconds is an ANR.
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching {
                if (signedIn && needsOwner(A11y.enabled(ctx), A11y.connected())) remind(ctx)
            }
            done()
        }, BIND_GRACE_MS)
    }

    private fun remind(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    ctx.getString(R.string.a11y_channel),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    setShowBadge(true)
                    description = ctx.getString(R.string.a11y_channel_desc)
                },
            )
        }
        val open = PendingIntent.getActivity(
            ctx,
            0,
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = ctx.getString(R.string.a11y_off_text)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_sync)
            .setContentTitle(ctx.getString(R.string.a11y_off_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { nm.notify(NOTIF_ID, n) }
    }

    private fun pending(ctx: Context) = PendingIntent.getBroadcast(
        ctx,
        REQUEST,
        Intent(ctx, A11yWatchReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private const val TAG = "A11yWatch"
}

class A11yWatchReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        if (intent?.action != A11yWatch.ACTION) return
        // Keeps the process alive while the system gets its chance to bind the service again.
        val pending = goAsync()
        A11yWatch.check(ctx.applicationContext) { pending.finish() }
    }
}
