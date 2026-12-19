package com.altomedia.adon

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.view.Surface

/**
 * Streams the screen as H.264 video: MediaProjection -> VirtualDisplay -> hardware encoder
 * surface (zero copy, almost no CPU). A static screen produces (almost) no data, and the
 * display is torn down entirely when nobody is watching.
 */
class CaptureService : Service() {

    companion object {
        /** The accessibility service owns the relay while it runs; the sync service owns it otherwise. */
        private fun sink(): VideoSink? = RemoteService.instance ?: SyncService.instance

        @Volatile var instance: CaptureService? = null
            private set

        fun start(ctx: Context, code: Int, data: Intent) {
            val i = Intent(ctx, CaptureService::class.java).putExtra("code", code).putExtra("data", data)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, CaptureService::class.java))
        }

        /** Message types (first byte of a binary WebSocket message). */
        private const val CHANNEL = "adon_bg"

        const val MSG_CONFIG = 3 // [3][w:2][h:2][SPS+PPS annex-B]
        const val MSG_FRAME = 4  // [4][key:1][annex-B access unit]
        const val MSG_JPEG = 5   // [5][jpeg bytes]

        /** Set to true to stream H.264 again; false uses the always-compatible JPEG path. */
        private const val USE_ENCODER = false
    }

    private val thread = HandlerThread("vit-enc").apply { start() }
    private val h = Handler(thread.looper)

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    private var surface: Surface? = null

    // Requested stream (all accessed on h)
    private var wantW = 0
    private var kbps = 2000
    private var fps = 30
    private var curKey = ""
    @Volatile var config: ByteArray? = null
        private set
    /** Average capture->encoded latency (ms) of recent frames. */
    @Volatile var encMs = 0f
        private set
    /** Frames handed to the viewers since the stream started. */
    @Volatile var framesSent = 0L
        private set
    /** True when the encoder produced nothing and the direct projection grabber took over. */
    @Volatile var jpegMode = false

    /** Full-resolution JPEG of one frame, filled only when a screenshot is asked for. */
    @Volatile var screenshotJpeg: ByteArray? = null
    @Volatile private var wantShot = false
        private set

    private var reader: ImageReader? = null
    private var lastJpegAt = 0L
    private var lastDbAt = 0L

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { if (id == 0) h.post { reconfigure() } } // rotation
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        if (projection != null) return START_NOT_STICKY
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val p = try { mpm.getMediaProjection(code, data) } catch (_: Exception) { null }
        if (p == null) { stopSelf(); return START_NOT_STICKY }
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { h.post { release() }; stopSelf() }
        }, h)
        projection = p
        instance = this
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, h)
        RemoteService.instance?.onCaptureChanged() ?: SyncService.instance?.updateCapture()
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 26) {
            // Drop the old, louder channel used by earlier builds.
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).deleteNotificationChannel("cap")
        }
        // Android forces a visible notification for a mediaProjection foreground service; there is
        // no supported way to run the projection without it. Keep it as quiet as the platform
        // allows: minimum importance, silent, no timestamp, no sound or vibration.
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val b = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "ADON", NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                    enableLights(false)
                    lockscreenVisibility = Notification.VISIBILITY_SECRET
                },
            )
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = b.setSmallIcon(R.drawable.ic_cast)
            .setContentTitle("ADON")
            .setContentText(getString(R.string.capture_running))
            .setContentIntent(pi)
            .setOngoing(true)
            .setShowWhen(false)
            .setLocalOnly(true)
            .setPriority(Notification.PRIORITY_MIN)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    override fun onDestroy() {
        instance = null
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        h.post { release(); projection?.stop(); projection = null }
        thread.quitSafely()
        RemoteService.instance?.onCaptureChanged()
        super.onDestroy()
    }

    /** width 0 stops the stream. */
    fun setStream(w: Int, kbps: Int, fps: Int) = h.post {
        wantW = w; this.kbps = kbps; this.fps = fps
        reconfigure()
    }

    fun requestKeyFrame() = h.post {
        try { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } catch (_: Exception) {}
    }

    private fun release() {
        reader?.close(); reader = null
        jpegMode = false
        display?.release(); display = null
        try { codec?.stop() } catch (_: Exception) {}
        codec?.release(); codec = null
        surface?.release(); surface = null
        config = null
        curKey = ""
    }

    private fun reconfigure() {
        try {
            reconfigureInner()
        } catch (e: Exception) {
            RemoteService.instance?.notifyAll("err", "Siaran layar gagal: ${e.message}")
            startJpegFallback("encoder gagal: ${e.message}")
        }
    }

    private fun reconfigureInner() {
        val p = projection ?: return
        if (wantW <= 0) { release(); return }
        // The encoder is what failed on real devices; the direct grabber below is the same proven
        // approach droidVNC-NG uses, and it needs nothing but the projection consent.
        if (!USE_ENCODER) { startJpegFallback("mode gambar"); return }
        val sz = DeviceInfo.screenSize(this)
        // Encoders want multiples of 16
        val tw = (minOf(wantW, sz.x) / 16 * 16).coerceAtLeast(160)
        val th = (sz.y.toLong() * tw / sz.x).toInt() / 16 * 16
        val key = "$tw:$th:$kbps:$fps"
        if (key == curKey && codec != null) {
            // Same encoder: just change bitrate on the fly if possible
            return
        }
        if (codec != null && curKey.startsWith("$tw:$th:")) {
            try {
                codec!!.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, kbps * 1000) })
                curKey = key
                return
            } catch (_: Exception) {}
        }
        release()
        val c = try { createEncoder(tw, th) } catch (e: Exception) {
            RemoteService.instance?.notifyAll("err", "Video encoder error: ${e.message}")
            return
        }
        codec = c
        curKey = key
        framesSent = 0
        val s = c.createInputSurface()
        surface = s
        c.start()
        display = p.createVirtualDisplay(
            "ADON", tw, th, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, s, null, h
        )
        // Some devices accept the encoder and then never emit a frame. If nothing arrives shortly,
        // grab the projection surface directly so the panel still sees the screen.
        h.postDelayed({
            if (wantW > 0 && framesSent == 0L && !jpegMode) startJpegFallback("encoder diam")
        }, 3000)
    }

    /**
     * Reads the projection surface straight into JPEG frames and writes them to the database.
     * No encoder, no relay, no accessibility service: only the projection consent is needed.
     */
    fun startJpegFallback(reason: String) {
        if (jpegMode && reader != null) return
        val p = projection ?: return
        jpegMode = true
        try {
            display?.release(); display = null
            try { codec?.stop() } catch (_: Exception) {}
            codec?.release(); codec = null
            surface?.release(); surface = null
            val sz = DeviceInfo.screenSize(this)
            val tw = (minOf(if (wantW > 0) wantW else 720, sz.x) / 8 * 8).coerceAtLeast(160)
            val th = (sz.y.toLong() * tw / sz.x).toInt() / 8 * 8
            val r = ImageReader.newInstance(tw, th, PixelFormat.RGBA_8888, 2)
            r.setOnImageAvailableListener({ ir ->
                val img = try { ir.acquireLatestImage() } catch (e: Exception) { null }
                if (img != null) {
                    try { publishJpeg(img) } catch (_: Exception) {} finally { img.close() }
                }
            }, h)
            display = p.createVirtualDisplay(
                "ADON", tw, th, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, h
            )
            reader = r
            RemoteService.instance?.notifyAll("ok", "Mode gambar langsung aktif ($reason)")
        } catch (e: Exception) {
            jpegMode = false
            RemoteService.instance?.notifyAll("err", "Gambar langsung gagal: ${e.message}")
        }
    }

    /** Asks the next frame to be kept as a full-resolution screenshot. */
    fun requestScreenshot() {
        screenshotJpeg = null
        wantShot = true
    }

    private fun publishJpeg(img: android.media.Image) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastJpegAt < 150) return
        lastJpegAt = now
        val plane = img.planes[0]
        val w = img.width
        val hgt = img.height
        val rowBytes = w * plane.pixelStride
        val data = ByteArray(rowBytes * hgt)
        val buf = plane.buffer
        if (plane.rowStride == rowBytes) {
            buf.rewind(); buf.get(data)
        } else {
            val row = ByteArray(plane.rowStride)
            for (y in 0 until hgt) {
                buf.position(y * plane.rowStride)
                val n = minOf(plane.rowStride, buf.remaining())
                buf.get(row, 0, n)
                System.arraycopy(row, 0, data, y * rowBytes, rowBytes)
            }
        }
        val full = Bitmap.createBitmap(w, hgt, Bitmap.Config.ARGB_8888)
        full.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(data))
        if (wantShot) {
            wantShot = false
            screenshotJpeg = runCatching {
                java.io.ByteArrayOutputStream(256 * 1024)
                    .also { full.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                    .toByteArray()
            }.getOrNull()
        }
        val tw = 540
        val scaled = if (w > tw) Bitmap.createScaledBitmap(full, tw, hgt * tw / w, true) else full
        val out = java.io.ByteArrayOutputStream(64 * 1024)
        scaled.compress(Bitmap.CompressFormat.JPEG, 55, out)
        if (scaled !== full) scaled.recycle()
        full.recycle()
        val jpeg = out.toByteArray()
        val msg = ByteArray(1 + jpeg.size)
        msg[0] = MSG_JPEG.toByte()
        System.arraycopy(jpeg, 0, msg, 1, jpeg.size)
        sink()?.broadcastJpeg(msg)
        framesSent++
        // The database copy is only a fallback for when the relay socket is down.
        if (now - lastDbAt > 1500) {
            lastDbAt = now
            val b64 = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)
            Bridge.publishMirrorFrame("data:image/jpeg;base64,$b64")
        }
    }

    private fun createEncoder(w: Int, hh: Int): MediaCodec {
        fun fmt(profile: Boolean) = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, hh).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, kbps * 1000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            // Repeat the last frame every 40 ms while idle: tiny P-frames that push the newest image
            // through encoder/decoder pipelines immediately instead of waiting for the next change
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 40_000)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // realtime
            if (Build.VERSION.SDK_INT >= 29) setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
            if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LATENCY, 1)
            if (profile) setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {}

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                // Most encoders put SPS and PPS in separate csd buffers, but some (several
                // Qualcomm and Samsung builds) put both NALs in csd-0 only. Requiring csd-1
                // silently produced no config at all => the viewer never got a picture.
                val sps = format.getByteBuffer("csd-0") ?: return
                val pps = format.getByteBuffer("csd-1")
                setConfig(w, hh, if (pps != null) bytes(sps) + bytes(pps) else bytes(sps))
            }

            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                if (codec !== this@CaptureService.codec) return
                try {
                    val buf = codec.getOutputBuffer(index)
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (isConfig) {
                            if (config == null) setConfig(w, hh, bytes(buf))
                        } else {
                            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                            val lat = (System.nanoTime() / 1000 - info.presentationTimeUs) / 1000f
                            if (lat in 0f..2000f) encMs = encMs * 0.9f + lat * 0.1f
                            val msg = ByteArray(2 + info.size)
                            msg[0] = MSG_FRAME.toByte(); msg[1] = if (key) 1 else 0
                            buf.get(msg, 2, info.size)
                            framesSent++
                            sink()?.broadcastVideo(msg, key)
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                } catch (_: IllegalStateException) {}
            }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                h.post { if (codec === this@CaptureService.codec) { release(); reconfigure() } }
            }
        }, h)
        try {
            c.configure(fmt(true), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (_: Exception) {
            c.reset()
            c.configure(fmt(false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        return c
    }

    private fun bytes(b: java.nio.ByteBuffer): ByteArray {
        val d = b.duplicate()
        return ByteArray(d.remaining()).also { d.get(it) }
    }

    private fun setConfig(w: Int, hh: Int, raw: ByteArray) {
        val csd = SpsFix.annexB(raw)
        val msg = ByteArray(5 + csd.size)
        msg[0] = MSG_CONFIG.toByte()
        msg[1] = (w shr 8).toByte(); msg[2] = w.toByte()
        msg[3] = (hh shr 8).toByte(); msg[4] = hh.toByte()
        System.arraycopy(csd, 0, msg, 5, csd.size)
        config = msg
        sink()?.broadcastConfig(msg)
    }
}
