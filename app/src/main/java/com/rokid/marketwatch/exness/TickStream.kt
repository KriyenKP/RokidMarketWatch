package com.rokid.marketwatch.exness

import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.security.SecureRandom
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** One live price update. */
data class Tick(val instrument: String, val bid: Double, val ask: Double, val time: Long /* epoch s */)

/**
 * Live bid/ask stream from the Exness ticks WebSocket, with automatic reconnect.
 * A minimal RFC 6455 client over TLS (Android has no built-in WebSocket client and we add no libraries):
 * text frames in, masked text/pong/close frames out. Callbacks run on the stream's own thread.
 */
class TickStream(
    private val client: ExnessClient,
    private val instruments: List<String>,
    private val onTick: (Tick) -> Unit,
    private val onState: (connected: Boolean, error: String?) -> Unit,
) {
    @Volatile private var running = false
    @Volatile private var socket: SSLSocket? = null
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread(::loop, "exness-ticks").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        thread?.interrupt()
        thread = null
    }

    private fun loop() {
        var backoffMs = 1_000L
        while (running) {
            try {
                connectAndRead { backoffMs = 1_000L }
            } catch (e: Exception) {
                if (!running) break
                Log.w(TAG, "tick stream dropped: ${e.message}")
                onState(false, e.message ?: e.javaClass.simpleName)
            } finally {
                runCatching { socket?.close() }
                socket = null
            }
            if (!running) break
            try { Thread.sleep(backoffMs) } catch (_: InterruptedException) { break }
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        }
    }

    private fun connectAndRead(onConnected: () -> Unit) {
        val base = URI(client.accessPoint())
        val path = "/v1/server-events/accounts/${client.creds.accountId}/ws/ticks"
        val host = base.host
        val port = if (base.port > 0) base.port else 443
        val s = (SSLSocketFactory.getDefault().createSocket(host, port) as SSLSocket).apply {
            soTimeout = READ_TIMEOUT_MS
            startHandshake()
        }
        socket = s
        val out = s.outputStream
        val inp = DataInputStream(BufferedInputStream(s.inputStream))

        // Opening handshake, signed like a GET of the same path.
        val key = Base64.encodeToString(ByteArray(16).also { rnd.nextBytes(it) }, Base64.NO_WRAP)
        val req = StringBuilder()
            .append("GET $path HTTP/1.1\r\n")
            .append("Host: $host\r\n")
            .append("Upgrade: websocket\r\nConnection: Upgrade\r\n")
            .append("Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n")
            .append("Sec-WebSocket-Protocol: exness-ws-protocol\r\n")
        client.signedHeaders(path).forEach { (k, v) -> req.append("$k: $v\r\n") }
        req.append("\r\n")
        out.write(req.toString().toByteArray(Charsets.UTF_8)); out.flush()

        val status = readLine(inp)
        while (readLine(inp).isNotEmpty()) { /* skip response headers */ }
        if (!status.contains(" 101 ")) throw IOException("Handshake failed: $status")

        sendText(out, JSONObject().put("id", "ticks-1").put("subscribe",
            JSONObject().put("event", "ticks").put("instruments", JSONArray(instruments))).toString())
        onConnected()
        onState(true, null)

        val message = StringBuilder()
        while (running) {
            val b0 = inp.readUnsignedByte()
            val b1 = inp.readUnsignedByte()
            val fin = b0 and 0x80 != 0
            val opcode = b0 and 0x0F
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) len = inp.readUnsignedShort().toLong()
            else if (len == 127L) len = inp.readLong()
            val mask = if (b1 and 0x80 != 0) ByteArray(4).also { inp.readFully(it) } else null
            if (len > MAX_FRAME) throw IOException("Frame too large: $len")
            val payload = ByteArray(len.toInt()).also { inp.readFully(it) }
            if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()

            when (opcode) {
                0x0, 0x1 -> {
                    message.append(String(payload, Charsets.UTF_8))
                    if (fin) { handle(message.toString()); message.setLength(0) }
                }
                0x8 -> { runCatching { sendFrame(out, 0x8, payload) }; throw IOException("Closed by server") }
                0x9 -> sendFrame(out, 0xA, payload) // ping → pong
                else -> Unit                          // pong / binary: ignore
            }
        }
    }

    private fun handle(text: String) {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (o.has("instrument") && o.has("bid") && o.has("ask")) {
            onTick(Tick(o.getString("instrument"), o.getDouble("bid"), o.getDouble("ask"),
                runCatching { ExnessClient.parseIso(o.getString("timestamp")) }
                    .getOrDefault(System.currentTimeMillis() / 1000)))
        } else if (o.has("code") && o.optInt("code") != 200) {
            Log.w(TAG, "tick stream message: $text")
            onState(true, o.optString("error_message").ifEmpty { "code ${o.optInt("code")}" })
        }
    }

    private fun sendText(out: OutputStream, text: String) = sendFrame(out, 0x1, text.toByteArray(Charsets.UTF_8))

    /** Client frames must be masked (RFC 6455 §5.3). */
    @Synchronized
    private fun sendFrame(out: OutputStream, opcode: Int, payload: ByteArray) {
        val header = java.io.ByteArrayOutputStream()
        header.write(0x80 or opcode)
        when {
            payload.size < 126 -> header.write(0x80 or payload.size)
            payload.size < 65536 -> { header.write(0x80 or 126); header.write(payload.size shr 8); header.write(payload.size and 0xFF) }
            else -> { header.write(0x80 or 127); for (i in 7 downTo 0) header.write(((payload.size.toLong() shr (8 * i)) and 0xFF).toInt()) }
        }
        val mask = ByteArray(4).also { rnd.nextBytes(it) }
        header.write(mask)
        val masked = ByteArray(payload.size) { (payload[it].toInt() xor mask[it % 4].toInt()).toByte() }
        out.write(header.toByteArray()); out.write(masked); out.flush()
    }

    private fun readLine(inp: DataInputStream): String {
        val sb = StringBuilder()
        while (true) {
            val c = inp.readUnsignedByte()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 8192) throw IOException("Header line too long")
        }
    }

    companion object {
        private const val TAG = "TickStream"
        /** Ticks arrive every ~0.5 s; a minute of silence means the connection is dead. */
        private const val READ_TIMEOUT_MS = 60_000
        private const val MAX_FRAME = 1L shl 20
        private val rnd = SecureRandom()
    }
}
