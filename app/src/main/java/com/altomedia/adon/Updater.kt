package com.altomedia.adon

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Updates the app without the admin doing anything: the release manifest in the repository is the
 * source of truth, so publishing a build is enough. A newer build is downloaded, verified, then
 * offered through a dialog when the app is open and a notification when it is not.
 */
object Updater {
    private const val MANIFEST_URL = "https://kdsmedia.github.io/ADON/ALTOMEDIA/update.json"
    private const val CHANNEL_ID = "adon_update"
    private const val NOTIF_ID = 21
    private const val TAG = "AdonUpdater"

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var readyFile: File? = null
    @Volatile private var readyVersion = ""
    @Volatile private var dialogShowing = false

    private data class Manifest(
        val versionCode: Int,
        val versionName: String,
        val url: String,
        val sha256: String,
    )

    fun versionCode(ctx: Context): Int = try {
        if (Build.VERSION.SDK_INT >= 28) {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode
        }
    } catch (e: Exception) {
        0
    }

    /**
     * Blocking check, meant for a worker thread. True means a newer build exists, so the caller does
     * not need to consult any other source.
     */
    fun checkNow(ctx: Context): Boolean = try {
        val manifest = fetchManifest()
        if (manifest == null || manifest.versionCode <= versionCode(ctx)) {
            false
        } else {
            download(ctx, manifest)
            true
        }
    } catch (e: Exception) {
        Log.w(TAG, "update check failed", e)
        false
    }

    fun showDialogIfReady(activity: Activity) {
        if (readyFile == null || dialogShowing || activity.isFinishing || activity.isDestroyed) return
        dialogShowing = true
        AlertDialog.Builder(activity)
            .setTitle("Pembaruan $readyVersion tersedia")
            .setMessage(
                "Versi terbaru sudah diunduh dan siap dipasang. " +
                    "Aplikasi akan diperbarui tanpa mengubah data yang sudah ada.",
            )
            .setPositiveButton("Pasang sekarang") { _, _ -> install(activity) }
            .setNegativeButton("Nanti") { _, _ -> Unit }
            .setOnDismissListener { dialogShowing = false }
            .show()
    }

    fun install(ctx: Context) {
        val file = readyFile ?: return
        try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "install intent failed", e)
        }
    }

    private fun fetchManifest(): Manifest? {
        val conn = URL("$MANIFEST_URL?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Cache-Control", "no-cache")
            if (conn.responseCode != 200) return null
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val code = json.optInt("versionCode", 0)
            val url = json.optString("url", "")
            if (code <= 0 || url.isBlank()) return null
            Manifest(
                versionCode = code,
                versionName = json.optString("versionName", code.toString()),
                url = url,
                sha256 = json.optString("sha256", "").lowercase(),
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun download(ctx: Context, manifest: Manifest) {
        val dir = File(ctx.filesDir, "apk").apply { mkdirs() }
        val out = File(dir, "adon-${manifest.versionName}.apk")
        if (out.exists() && manifest.sha256.isNotEmpty() && sha256(out) != manifest.sha256) out.delete()
        if (!out.exists() || out.length() == 0L) {
            val conn = URL(manifest.url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 20_000
                conn.readTimeout = 60_000
                conn.instanceFollowRedirects = true
                if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
                conn.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
            } finally {
                conn.disconnect()
            }
        }
        if (manifest.sha256.isNotEmpty() && sha256(out) != manifest.sha256) {
            out.delete()
            throw IOException("checksum tidak cocok")
        }
        readyFile = out
        readyVersion = manifest.versionName
        notifyReady(ctx, manifest.versionName)
        main.post { (ctx as? Activity)?.let { showDialogIfReady(it) } }
    }

    private fun sha256(file: File): String = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        ""
    }

    private fun notifyReady(ctx: Context, version: String) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Pembaruan aplikasi", NotificationManager.IMPORTANCE_HIGH),
                )
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            val open = PendingIntent.getActivity(
                ctx, 20, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags,
            )
            val install = PendingIntent.getBroadcast(ctx, 21, Intent(ctx, InstallActionReceiver::class.java), flags)
            val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Pembaruan ADON $version siap")
                .setContentText("Ketuk untuk memasang versi terbaru")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setAutoCancel(true)
                .setContentIntent(open)
                .addAction(0, "Pasang", install)
                .build()
            NotificationManagerCompat.from(ctx).notify(NOTIF_ID, n)
        } catch (e: Exception) {
            Log.w(TAG, "update notification failed", e)
        }
    }
}

/** Lets the notification button open the installer without going through the app screen. */
class InstallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        Updater.install(context)
    }
}
