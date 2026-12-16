package com.vvtool.vitremote

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Drives the hand-written HTTP/WebSocket server over a real socket: framing, PIN handling,
 * fragmentation and the close path are exactly what a browser exercises.
 */
class WebServerTest {

    private val html = "<!doctype html><title>vitRemote</title>".toByteArray()
    private val pin = "305734"
    private lateinit var server: WebServer
    private var port = 0
    private lateinit var rec: Recorder

    private class Recorder : WebServer.Listener {
        val opened = LinkedBlockingQueue<WebServer.Client>()
        val texts = LinkedBlockingQueue<String>()
        val closed = CountDownLatch(1)
        override fun onOpen(c: WebServer.Client) { opened.put(c) }
        override fun onText(c: WebServer.Client, msg: String) { texts.put(msg) }
        override fun onClose(c: WebServer.Client) { closed.countDown() }
    }

    @Before
    fun setUp() {
        port = ServerSocket(0).use { it.localPort }
        rec = Recorder()
        server = WebServer(port, pin, html, rec)
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    // ---- HTTP -------------------------------------------------------------------

    @Test
    fun `serves the page gzipped and plain`() {
        val gz = get("/", gzip = true)
        assertTrue("status line: ${gz.head}", gz.head.startsWith("HTTP/1.1 200"))
        assertTrue(gz.head.contains("Content-Encoding: gzip"))
        assertArrayEquals(html, GZIPInputStream(gz.body.inputStream()).readBytes())

        val plain = get("/")
        assertTrue(plain.head.startsWith("HTTP/1.1 200"))
        assertArrayEquals(html, plain.body)
    }

    @Test
    fun `unknown paths are 404`() {
        assertTrue(get("/favicon.ico").head.startsWith("HTTP/1.1 404"))
    }

    @Test
    fun `websocket path without a key header is not upgraded`() {
        assertTrue(get("/ws?k=$pin").head.startsWith("HTTP/1.1 404"))
    }

    @Test
    fun `wrong pin is rejected before the upgrade`() {
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 3000
            s.getOutputStream().write(wsRequest("/ws?k=000000").toByteArray())
            s.getOutputStream().flush()
            val head = readHead(s.getInputStream())
            assertTrue("expected 401, got $head", head.startsWith("HTTP/1.1 401"))
        }
        assertTrue("no client should have been opened", rec.opened.isEmpty())
    }

    // ---- WebSocket handshake -----------------------------------------------------

    @Test
    fun `handshake matches the RFC 6455 example`() {
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 3000
            s.getOutputStream().write(wsRequest("/ws?k=$pin").toByteArray())
            s.getOutputStream().flush()
            val head = readHead(s.getInputStream())
            assertTrue(head.startsWith("HTTP/1.1 101"))
            // RFC 6455 section 1.3: key "dGhlIHNhbXBsZSBub25jZQ==" => this accept value
            assertTrue(head.contains("Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo="))
        }
    }

    @Test
    fun `base64 matches the reference encoder`() {
        assertEquals("", WebServer.base64(ByteArray(0)))
        assertEquals("Zg==", WebServer.base64("f".toByteArray()))
        assertEquals("Zm8=", WebServer.base64("fo".toByteArray()))
        assertEquals("Zm9v", WebServer.base64("foo".toByteArray()))
        assertEquals("Zm9vYg==", WebServer.base64("foob".toByteArray()))
        assertEquals("Zm9vYmE=", WebServer.base64("fooba".toByteArray()))
        assertEquals("Zm9vYmFy", WebServer.base64("foobar".toByteArray()))
    }

    // ---- WebSocket messages ------------------------------------------------------

    @Test
    fun `delivers masked text frames`() {
        withSocket { s ->
            handshake(s)
            send(s.getOutputStream(), 0x1, "i".toByteArray())
            assertEquals("i", rec.texts.poll(3, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `delivers frames with a 16 bit length`() {
        val long = "x:".padEnd(200, 'a')
        withSocket { s ->
            handshake(s)
            send(s.getOutputStream(), 0x1, long.toByteArray())
            assertEquals(long, rec.texts.poll(3, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `reassembles a fragmented message`() {
        withSocket { s ->
            handshake(s)
            val out = s.getOutputStream()
            // Browsers may split a long paste across frames; the tail used to be dropped
            send(out, 0x1, "a:ba".toByteArray(), fin = false)
            send(out, 0x0, "ck".toByteArray(), fin = true)
            assertEquals("a:back", rec.texts.poll(3, TimeUnit.SECONDS))
            assertTrue("must be delivered as one message", rec.texts.isEmpty())
        }
    }

    @Test
    fun `answers ping with pong`() {
        withSocket { s ->
            handshake(s)
            send(s.getOutputStream(), 0x9, byteArrayOf(1, 2, 3))
            val f = readFrame(s.getInputStream())
            assertEquals(0xA, f.op)
            assertArrayEquals(byteArrayOf(1, 2, 3), f.data)
        }
    }

    @Test
    fun `close frame is echoed and reported`() {
        withSocket { s ->
            handshake(s)
            send(s.getOutputStream(), 0x8, byteArrayOf(0x03, 0xE8.toByte()))
            val f = readFrame(s.getInputStream())
            assertEquals(0x8, f.op)
            assertTrue("onClose must fire", rec.closed.await(3, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `oversized messages are closed with 1009 instead of hanging`() {
        withSocket { s ->
            handshake(s)
            val out = s.getOutputStream()
            // Header only: a declared length above the limit must be rejected up front
            out.write(byteArrayOf(0x81.toByte(), (0x80 or 127).toByte(), 0, 0, 0, 0, 0, 0x0F, 0x42, 0x41))
            out.flush()
            val f = readFrame(s.getInputStream())
            assertEquals(0x8, f.op)
            assertEquals(1009, ((f.data[0].toInt() and 0xff) shl 8) or (f.data[1].toInt() and 0xff))
            assertTrue(rec.closed.await(3, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `server frames use the right length encoding`() {
        withSocket { s ->
            handshake(s)
            val c = rec.opened.poll(3, TimeUnit.SECONDS)!!
            val inp = s.getInputStream()

            c.send("a".repeat(10))
            readFrame(inp).let { assertEquals(10, it.data.size); assertEquals(0x1, it.op) }

            c.send("b".repeat(300))
            readFrame(inp).let { assertEquals(300, it.data.size) }

            c.send("c".repeat(70000))
            readFrame(inp).let { assertEquals(70000, it.data.size) }

            c.sendBin(byteArrayOf(3, 1, 2, 3))
            readFrame(inp).let { assertEquals(0x2, it.op); assertEquals(4, it.data.size) }
        }
    }

    // ---- helpers ----------------------------------------------------------------

    private fun httpRequest(path: String, gzip: Boolean) =
        "GET $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n" +
            (if (gzip) "Accept-Encoding: gzip\r\n" else "") + "\r\n"

    private fun wsRequest(path: String) =
        "GET $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: Upgrade\r\n" +
            "Upgrade: websocket\r\nSec-WebSocket-Version: 13\r\n" +
            "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n"

    private class Response(val head: String, val body: ByteArray)

    private fun get(path: String, gzip: Boolean = false): Response {
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 3000
            s.getOutputStream().write(httpRequest(path, gzip).toByteArray())
            s.getOutputStream().flush()
            val inp = s.getInputStream()
            val head = readHead(inp)
            val len = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
            val body = ByteArray(len)
            readFully(inp, body, len)
            return Response(head, body)
        }
    }

    private fun withSocket(block: (Socket) -> Unit) {
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 3000
            block(s)
        }
    }

    private fun handshake(s: Socket) {
        s.getOutputStream().write(wsRequest("/ws?k=$pin").toByteArray())
        s.getOutputStream().flush()
        val head = readHead(s.getInputStream())
        assertTrue("handshake failed: $head", head.startsWith("HTTP/1.1 101"))
    }

    private fun readHead(inp: InputStream): String {
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n")) {
            val b = inp.read()
            if (b < 0) break
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private class Frame(val op: Int, val fin: Boolean, val data: ByteArray)

    private fun readFrame(inp: InputStream): Frame {
        val h = ByteArray(2)
        readFully(inp, h, 2)
        val fin = h[0].toInt() and 0x80 != 0
        val op = h[0].toInt() and 0x0F
        var len = h[1].toInt() and 0x7F
        if (len == 126) {
            val e = ByteArray(2); readFully(inp, e, 2)
            len = ((e[0].toInt() and 0xFF) shl 8) or (e[1].toInt() and 0xFF)
        } else if (len == 127) {
            val e = ByteArray(8); readFully(inp, e, 8)
            var l = 0L
            for (b in e) l = (l shl 8) or (b.toLong() and 0xFF)
            len = l.toInt()
        }
        val data = ByteArray(len)
        readFully(inp, data, len)
        return Frame(op, fin, data)
    }

    /** Writes a client frame; browsers always mask, so the test does too. */
    private fun send(out: OutputStream, op: Int, payload: ByteArray, fin: Boolean = true) {
        val mask = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val b = ByteArrayOutputStream()
        b.write((if (fin) 0x80 else 0) or op)
        when {
            payload.size < 126 -> b.write(0x80 or payload.size)
            payload.size < 65536 -> {
                b.write(0x80 or 126); b.write(payload.size shr 8); b.write(payload.size and 0xFF)
            }
            else -> {
                b.write(0x80 or 127)
                for (i in 7 downTo 0) b.write(((payload.size.toLong() shr (8 * i)) and 0xFF).toInt())
            }
        }
        b.write(mask)
        val masked = payload.copyOf()
        for (i in masked.indices) masked[i] = (masked[i].toInt() xor mask[i and 3].toInt()).toByte()
        b.write(masked)
        out.write(b.toByteArray())
        out.flush()
    }

    private fun readFully(inp: InputStream, b: ByteArray, n: Int) {
        var off = 0
        while (off < n) {
            val r = inp.read(b, off, n - off)
            if (r < 0) throw java.io.EOFException()
            off += r
        }
    }
}
