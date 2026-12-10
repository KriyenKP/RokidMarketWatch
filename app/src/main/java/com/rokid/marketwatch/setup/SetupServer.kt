package com.rokid.marketwatch.setup

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.rokid.marketwatch.exness.Credentials
import com.rokid.marketwatch.exness.ExnessClient
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom

/**
 * One-time setup page served by the glasses on the local Wi-Fi.
 * The glasses show a short link, http://<glasses-ip>:<port>/<6-digit code>, to type into a phone on the same
 * Wi-Fi; the phone fills in the Exness credentials, the glasses check them against Exness, and on success hand
 * them to [onCredentials] and shut the server down. Only the one-time code is answered, and after
 * [MAX_MISSES] wrong paths the server stops (the activity then starts a new one with a new code).
 */
class SetupServer(
    private val context: Context,
    private val onCredentials: (Credentials) -> Unit,
) {
    val token: String = randomToken()
    @Volatile private var misses = 0
    @Volatile var url: String? = null; private set
    @Volatile private var server: ServerSocket? = null

    /** Starts listening on the Wi-Fi address; returns the setup URL, or null if not on a network. */
    fun start(): String? {
        stop()
        val ip = wifiAddress() ?: return null
        val ss = runCatching { ServerSocket(PORT, 4, ip) }.getOrElse { ServerSocket(0, 4, ip) }
        server = ss
        url = "http://${ip.hostAddress}:${ss.localPort}/$token"
        Thread({ acceptLoop(ss) }, "setup-server").apply { isDaemon = true; start() }
        return url
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        url = null
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val s = runCatching { ss.accept() }.getOrNull() ?: break
            runCatching { s.use { handle(it) } }.onFailure { Log.w(TAG, "request failed", it) }
        }
    }

    private fun handle(s: Socket) {
        s.soTimeout = 15_000
        val inp = BufferedInputStream(s.getInputStream())
        val requestLine = readLine(inp)
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(inp)
            if (line.isEmpty()) break
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        val parts = requestLine.split(" ")
        val method = parts.getOrNull(0) ?: ""
        val path = parts.getOrNull(1)?.substringBefore('?') ?: ""
        Log.i(TAG, "$method ${if (path == "/$token") "/<code>" else path} from ${s.inetAddress.hostAddress}")

        if (path != "/$token") {
            if (path != "/favicon.ico" && ++misses >= MAX_MISSES) stop()
            return respond(s, 404, "<h1>Not found</h1><p>Check the link shown on the glasses.</p>")
        }
        when (method) {
            "GET" -> respond(s, 200, form())
            "POST" -> {
                val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 16_384) ?: 0
                val body = String(readExactly(inp, len), Charsets.UTF_8)
                val f = parseForm(body)
                val creds = Credentials(
                    apiKey = f["key"].orEmpty().trim(),
                    secretHex = f["secret"].orEmpty().replace(Regex("\\s"), ""),
                    accountId = f["account"].orEmpty().trim(),
                    gateway = f["gateway"].orEmpty().trim().ifEmpty { DEFAULT_GATEWAY },
                )
                val error = creds.problem() ?: runCatching { ExnessClient(creds).accessPoint(); null }
                    .getOrElse { "Exness rejected these details (${it.message}). Check the key, secret and account." }
                Log.i(TAG, if (error == null) "credentials accepted" else "credentials rejected: $error")
                if (error != null) {
                    respond(s, 200, form(error, creds))
                } else {
                    respond(s, 200, page("Connected ✓", "<p>Your glasses are now showing live prices. You can close this page.</p>"))
                    onCredentials(creds)
                    stop()
                }
            }
            else -> respond(s, 405, "<h1>Method not allowed</h1>")
        }
    }

    private fun form(error: String? = null, c: Credentials? = null): String = page("Market Watch setup", """
        <p>Enter your <b>read-only</b> Exness Trader API key. Create one in your Exness Personal Area under API key management.</p>
        ${if (error != null) "<p class=err>${esc(error)}</p>" else ""}
        <form method=post>
          <label>API key<input name=key autocomplete=off autocapitalize=none placeholder="exnsk-…" value="${esc(c?.apiKey)}"></label>
          <label>Secret (private key, 128 characters)<textarea name=secret rows=3 autocomplete=off autocapitalize=none spellcheck=false></textarea></label>
          <label>Account number<input name=account inputmode=numeric value="${esc(c?.accountId)}"></label>
          <label>Gateway host<input name=gateway autocapitalize=none value="${esc(c?.gateway ?: DEFAULT_GATEWAY)}"></label>
          <button>Connect glasses</button>
        </form>
        <p class=note>Sent only to your glasses on this Wi-Fi; they store it encrypted and talk to Exness directly.</p>
    """.trimIndent())

    private fun page(title: String, body: String) = """
        <!doctype html><html><head><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">
        <title>${esc(title)}</title><style>
        body{font-family:system-ui,sans-serif;background:#0d0f0e;color:#e8ece9;margin:0;padding:20px;max-width:520px}
        h1{font-size:1.4em;color:#7cff9a}label{display:block;margin:14px 0 4px;font-size:.9em;color:#b0b8b3}
        input,textarea{display:block;width:100%;box-sizing:border-box;margin-top:4px;padding:10px;font-size:16px;
        background:#1a1d1b;color:#fff;border:1px solid #3a403c;border-radius:8px;font-family:ui-monospace,monospace}
        button{margin-top:18px;width:100%;padding:12px;font-size:17px;font-weight:600;background:#7cff9a;color:#000;border:0;border-radius:8px}
        .err{background:#3a1515;color:#ff9a9a;padding:10px;border-radius:8px}.note{font-size:.8em;color:#7d8580}
        </style></head><body><h1>${esc(title)}</h1>$body</body></html>
    """.trimIndent()

    private fun respond(s: Socket, code: Int, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val status = when (code) { 200 -> "OK"; 404 -> "Not Found"; else -> "Error" }
        val head = "HTTP/1.1 $code $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
        s.getOutputStream().apply { write(head.toByteArray(Charsets.UTF_8)); write(bytes); flush() }
    }

    private fun wifiAddress(): InetAddress? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val link = cm.getLinkProperties(cm.activeNetwork) ?: return null
        return link.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
    }

    private fun readLine(inp: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val c = inp.read()
            if (c < 0 || c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 8192) throw IllegalStateException("line too long")
        }
    }

    private fun readExactly(inp: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var off = 0
        while (off < n) { val r = inp.read(b, off, n - off); if (r < 0) break; off += r }
        return b.copyOf(off)
    }

    private fun parseForm(body: String): Map<String, String> = body.split('&').mapNotNull {
        val i = it.indexOf('=')
        if (i <= 0) null else URLDecoder.decode(it.substring(0, i), "UTF-8") to URLDecoder.decode(it.substring(i + 1), "UTF-8")
    }.toMap()

    private fun esc(s: String?) = (s ?: "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    companion object {
        private const val TAG = "SetupServer"
        private const val PORT = 8765
        const val DEFAULT_GATEWAY = "api.exness.com"
        private const val MAX_MISSES = 20
        private fun randomToken(): String = "%06d".format(SecureRandom().nextInt(1_000_000))
    }
}
