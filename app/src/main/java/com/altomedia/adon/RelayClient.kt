package com.altomedia.adon

import android.util.Base64
import android.util.Log
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Dials out to the relay worker so the panel can see and drive this phone even though the
 * phone has no reachable address. It speaks the same protocol as [WebServer]'s /ws, so the
 * control code has one path regardless of how the admin connected.
 */
class RelayClient(
    private val owner: RelayHost, private val prefs: Prefs) : Viewer {

    companion object {
        private const val TAG = "AdonRelay"
        private const val QUEUE_LIMIT = 3
        private const val PING_EVERY_MS = 25_000L

        /** A half-open link accepts writes forever and never delivers: silence this long is dead. */
        private const val SILENT_LIMIT_MS = 120_000L

        /** Generous ceiling: 1080p keyframes reach a few hundred kilobytes. */
        private const val MAX_FRAME = 8L * 1024 * 1024
    }

    @Volatile override var liveWidth = 0
    @Volatile override var kbps = 2000
    @Volatile override var fps = 30
    @Volatile override var lastFrameCrc = 0L
    override val addr = "relay"

    @Volatile private var running = true
    @Volatile private var socket: SSLSocket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var needKey = true
    @Volatile private var lastPing = 0L

    /** Time of the last inbound frame; a ping that never comes back means the socket is gone. */
    @Volatile private var lastRx = 0L

    /** Last video frame handed to the socket: no viewers means no traffic and nothing to probe. */
    @Volatile private var lastTx = 0L

    private val video = LinkedBlockingQueue<ByteArray>(QUEUE_LIMIT)
    private val writeLock = Any()

    fun start() {
        Thread({ loop() }, "adon-relay").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        closeSocket()
    }

    private fun loop() {
        var backoff = 2_000L
        while (running) {
            try {
                connectOnce()
                backoff = 2_000L
            } catch (e: Exception) {
                val why = e.message ?: e.javaClass.simpleName
                RemoteService.relayError = why
                SyncService.relayError = why
                Log.w(TAG, "sambungan relay berakhir", e)
            } finally {
                closeSocket()
                liveWidth = 0
                owner.onRelayClosed(this)
            }
            if (!running) break
            try {
                Thread.sleep(backoff)
            } catch (e: InterruptedException) {
                break
            }
            // Projection is live video: waiting half a minute to reconnect looks like a hang.
            backoff = (backoff * 2).coerceAtMost(5_000L)
        }
    }

    private fun connectOnce() {
        val token = idToken() ?: throw IllegalStateException("belum login")
        val uri = relayUri() ?: throw IllegalStateException("URL worker tidak valid")
        val host = uri.host ?: throw IllegalStateException("host worker kosong")
        val port = if (uri.port > 0) uri.port else 443
        val path = "/proyeksi/${Bridge.deviceId}?role=device&token=" + URLEncoder.encode(token, "UTF-8")

        val tcp = SSLSocketFactory.getDefault().createSocket() as SSLSocket
        tcp.connect(InetSocketAddress(host, port), 15_000)
        tcp.soTimeout = 0
        tcp.sslParameters = tcp.sslParameters.apply { serverNames = listOf(SNIHostName(host)) }
        tcp.startHandshake()
        socket = tcp

        val key = Base64.encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP)
        val request = "GET $path HTTP/1.1\r\n" +
            "Host: $host\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\n" +
            "Sec-WebSocket-Version: 13\r\n\r\n"
        val os = tcp.outputStream
        os.write(request.toByteArray(Charsets.UTF_8))
        os.flush()

        val input = tcp.inputStream
        val status = readHandshake(input)
        if (!status.contains(" 101 ")) throw IllegalStateException("ditolak relay: $status")

        out = os
        needKey = true
        lastPing = System.currentTimeMillis()
        lastRx = lastPing
        owner.onRelayOpen(this)
        Thread({ pumpVideo() }, "adon-relay-vid").apply { isDaemon = true }.start()
        val self = tcp
        Thread({ pingLoop(self) }, "adon-relay-ping").apply { isDaemon = true }.start()
        readFrames(input)
    }

    /** Reads the status line and discards the headers; the body is the frame stream. */
    private fun readHandshake(input: InputStream): String {
        val head = StringBuilder()
        var match = 0
        while (match < 4) {
            val b = input.read()
            if (b < 0) throw IllegalStateException("relay menutup sambungan saat handshake")
            head.append(b.toChar())
            match = when {
                b == '\r'.code && (match == 0 || match == 2) -> match + 1
                b == '\n'.code && (match == 1 || match == 3) -> match + 1
                else -> 0
            }
            if (head.length > 8192) throw IllegalStateException("balasan relay terlalu panjang")
        }
        return head.lineSequence().firstOrNull().orEmpty()
    }

    private fun readFrames(input: InputStream) {
        while (running) {
            val b0 = input.read()
            if (b0 < 0) return
            val b1 = input.read()
            if (b1 < 0) return
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var length = (b1 and 0x7F).toLong()
            if (length == 126L) {
                length = ((input.read() shl 8) or input.read()).toLong()
            } else if (length == 127L) {
                length = 0
                repeat(8) { length = (length shl 8) or input.read().toLong() }
            }
            // A 1080p keyframe is far larger than 64 KB; the old fixed buffer killed the link.
            if (length > MAX_FRAME) throw IllegalStateException("frame relay terlalu besar")
            val mask = if (masked) ByteArray(4).also { readFully(input, it) } else null
            val payload = ByteArray(length.toInt())
            readFully(input, payload)
            lastRx = System.currentTimeMillis()
            if (mask != null) {
                for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            }
            when (opcode) {
                0x1 -> owner.onRelayText(this, String(payload, Charsets.UTF_8))
                0x8 -> return
                0x9 -> writeFrame(0xA, payload)
            }
            if (System.currentTimeMillis() - lastPing > PING_EVERY_MS) {
                lastPing = System.currentTimeMillis()
                writeFrame(0x9, ByteArray(0))
            }
        }
    }

    private fun readFully(input: InputStream, target: ByteArray) {
        var read = 0
        while (read < target.size) {
            val n = input.read(target, read, target.size - read)
            if (n < 0) throw IllegalStateException("relay menutup sambungan")
            read += n
        }
    }

    /** Keeps the room alive while nothing is being sent; a silent socket gets dropped. */
    private fun pingLoop(owner: SSLSocket) {
        while (running && socket === owner) {
            try {
                Thread.sleep(20_000)
            } catch (e: InterruptedException) {
                return
            }
            if (!running || socket !== owner) return
            val silent = System.currentTimeMillis() - lastRx > SILENT_LIMIT_MS
            val streaming = System.currentTimeMillis() - lastTx < 60_000
            if (silent && streaming) {
                Log.w(TAG, "relay diam ${System.currentTimeMillis() - lastRx} ms — menyambung ulang")
                closeSocket()
                return
            }
            writeFrame(0x9, ByteArray(0))
        }
    }

    private fun pumpVideo() {
        try {
            while (running) {
                val frame = video.take()
                writeFrame(0x2, frame)
                lastTx = System.currentTimeMillis()
            }
        } catch (e: Exception) {
            // Socket gone: the main loop reconnects and re-queues nothing, the panel asks again.
        }
    }

    private fun writeFrame(opcode: Int, data: ByteArray) {
        val os = out ?: return
        synchronized(writeLock) {
            try {
                val header = java.io.ByteArrayOutputStream(14)
                header.write(0x80 or opcode)
                val length = data.size
                when {
                    length < 126 -> header.write(0x80 or length)
                    length < 65536 -> {
                        header.write(0x80 or 126)
                        header.write(length shr 8)
                        header.write(length and 0xFF)
                    }
                    else -> {
                        header.write(0x80 or 127)
                        for (shift in 7 downTo 0) header.write(((length.toLong() shr (8 * shift)) and 0xFF).toInt())
                    }
                }
                val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
                header.write(mask)
                val body = ByteArray(length) { i -> (data[i].toInt() xor mask[i and 3].toInt()).toByte() }
                os.write(header.toByteArray())
                os.write(body)
                os.flush()
            } catch (e: Exception) {
                closeSocket()
            }
        }
    }

    private fun closeSocket() {
        try { socket?.close() } catch (e: Exception) {}
        socket = null
        out = null
    }

    private fun relayUri(): URI? = try {
        val base = prefs.r2Worker.ifBlank { DEFAULT_R2_WORKER }.trimEnd('/')
        val wss = base.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
        URI(wss)
    } catch (e: Exception) {
        null
    }

    private fun idToken(): String? {
        val user = Cloud.user ?: return null
        val latch = CountDownLatch(1)
        var token: String? = null
        user.getIdToken(false).addOnCompleteListener { task ->
            token = if (task.isSuccessful) task.result?.token else null
            latch.countDown()
        }
        latch.await(15, TimeUnit.SECONDS)
        return token
    }

    // ---------------- Viewer ----------------

    override fun send(text: String) = writeFrame(0x1, text.toByteArray(Charsets.UTF_8))

    override fun sendBin(data: ByteArray) = writeFrame(0x2, data)

    override fun queueVideo(data: ByteArray, key: Boolean, config: Boolean): Boolean {
        if (config) {
            video.clear()
            video.offer(data)
            needKey = true
            return true
        }
        if (key) {
            if (video.size > 2) video.clear()
            needKey = false
        } else if (needKey) {
            return false
        } else if (video.size > 2) {
            // The link is slower than the encoder: drop P-frames and wait for a keyframe.
            video.clear()
            needKey = true
            return false
        }
        video.offer(data)
        return true
    }
}
