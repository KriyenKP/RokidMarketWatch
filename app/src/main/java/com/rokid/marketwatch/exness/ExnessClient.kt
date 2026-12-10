package com.rokid.marketwatch.exness

import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A user's read-only Exness Trader API credentials. */
data class Credentials(
    val apiKey: String,       // "exnsk-…"
    val secretHex: String,    // 128 hex chars: 32-byte Ed25519 seed + 32-byte public key
    val accountId: String,
    val gateway: String,      // discovery host from Exness Key Management, e.g. api.exness.com
) {
    val seed: ByteArray get() = hexToBytes(secretHex.trim()).copyOf(32)

    companion object {
        /** Parses the setup QR made by the phone page: MW1|apiKey|secretHex|accountId|gateway */
        fun fromQr(text: String): Credentials? {
            val p = text.trim().split('|')
            if (p.size != 5 || p[0] != "MW1") return null
            return Credentials(p[1].trim(), p[2].trim().lowercase(), p[3].trim(), p[4].trim().ifEmpty { "api.exness.com" })
        }
    }

    /** Basic shape checks, so typos are caught before a network round trip. */
    fun problem(): String? = when {
        !apiKey.startsWith("exnsk-") -> "API key should start with exnsk-"
        !secretHex.trim().matches(Regex("[0-9a-fA-F]{64}([0-9a-fA-F]{64})?")) -> "Secret should be 128 hex characters"
        !accountId.matches(Regex("\\d{1,20}")) -> "Account number should be digits only"
        gateway.isBlank() -> "Gateway host is required"
        else -> null
    }
}

class ExnessException(val httpCode: Int, message: String) : Exception(message)

/** One bar: start time (epoch s) and bid close. */
data class Bar(val time: Long, val close: Double)

/**
 * Minimal client for the official Exness Trader API (https://www.exness-api.com).
 * Every request is signed with Ed25519 over a JSON payload (EXN-DATA). Blocking; call off the main thread.
 */
class ExnessClient(val creds: Credentials, knownAccessPoint: String? = null) {

    @Volatile private var accessPoint: String? = knownAccessPoint

    /** Account REST/WebSocket base URL, discovered once via the gateway and cached. */
    fun accessPoint(): String = accessPoint ?: synchronized(this) { accessPoint ?: discover() }

    private fun discover(): String = run {
        val gw = creds.gateway.trim().removeSuffix("/").let { if (it.startsWith("http")) it else "https://$it" }
        val json = JSONObject(get(gw, "/v1/trading/access-point?account_id=${creds.accountId}"))
        json.getString("access_point").removeSuffix("/").also { accessPoint = it }
    }

    /** Names of every instrument this account can trade (e.g. USTEC, EURUSD, AAPL). */
    fun instruments(): List<String> {
        val arr = JSONObject(get(accessPoint(), "/v1/configuration/accounts/${creds.accountId}/instruments")).getJSONArray("instruments")
        return (0 until arr.length()).map { arr.getString(it) }
    }

    /** The latest [count] bars of [timeframe] (an Exness code such as M1, M5, H4, D1), oldest first. */
    fun candles(instrument: String, timeframe: String, count: Int): List<Bar> {
        // A negative count walks backwards from `from`, giving the most recent bars.
        val now = isoSeconds(System.currentTimeMillis()) // bars starting at or before now
        val body = get(accessPoint(), "/v1/market-data/accounts/${creds.accountId}/candles" +
            "?instrument=$instrument&timeframe=$timeframe&price_type=bid&from=$now&count=-$count")
        val arr = JSONObject(body).getJSONArray("candles")
        return (0 until arr.length()).map { i ->
            val c = arr.getJSONObject(i)
            Bar(parseIso(c.getString("time")), c.getDouble("close"))
        }.sortedBy { it.time }
    }

    /** Signed headers for a GET of [pathQuery] (also used for the WebSocket handshake). */
    fun signedHeaders(pathQuery: String): Map<String, String> {
        val ts = System.currentTimeMillis()
        val payload = "{\"api_key\":\"${creds.apiKey}\",\"idempotency_key\":\"\",\"timestamp\":$ts," +
            "\"sign_version\":1,\"method\":\"GET\",\"path\":\"$pathQuery\",\"body_hash\":\"$EMPTY_BODY_HASH\"}"
        val data = payload.toByteArray(Charsets.UTF_8)
        return linkedMapOf(
            "EXN-API-KEY" to creds.apiKey,
            "EXN-IDEMPOTENCY-KEY" to "",
            "EXN-TIMESTAMP" to ts.toString(),
            "EXN-SIGN-VERSION" to "1",
            "EXN-DATA" to b64url(data),
            "EXN-SIGN" to b64url(Ed25519.sign(creds.seed, data)),
        )
    }

    private fun get(base: String, pathQuery: String): String {
        val hdrs = signedHeaders(pathQuery)
        val conn = (URL(base + pathQuery).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            hdrs.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        // No disconnect(): reading the body to the end lets the TLS connection be reused (keep-alive).
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw ExnessException(code, errorMessage(code, text))
        return text
    }

    private fun errorMessage(code: Int, body: String): String {
        val msg = runCatching { JSONObject(body).let { it.optString("error_message").ifEmpty { it.optString("description") } } }
            .getOrNull().orEmpty()
        return "HTTP $code${if (msg.isNotEmpty()) " $msg" else ""}"
    }

    companion object {
        /** base64url(sha256("")) — every GET signs an empty body. */
        val EMPTY_BODY_HASH: String = b64url(MessageDigest.getInstance("SHA-256").digest(ByteArray(0)))

        fun b64url(b: ByteArray): String =
            Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

        private fun isoSeconds(ms: Long): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        /** Parses "2026-12-10T07:06:00+00:00" (optionally with fractional seconds or Z) to epoch seconds. */
        fun parseIso(s: String): Long {
            val m = Regex("(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})(\\.\\d+)?(Z|[+-]\\d{2}:?\\d{2})?").find(s)
                ?: throw IllegalArgumentException("Bad time: $s")
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            var sec = f.parse(m.groupValues[1])!!.time / 1000
            val zone = m.groupValues[3]
            if (zone.isNotEmpty() && zone != "Z") {
                val sign = if (zone[0] == '-') -1 else 1
                val digits = zone.substring(1).replace(":", "")
                sec -= sign * (digits.substring(0, 2).toInt() * 3600L + digits.substring(2, 4).toInt() * 60L)
            }
            return sec
        }
    }
}

internal fun hexToBytes(hex: String): ByteArray =
    ByteArray(hex.length / 2) { ((Character.digit(hex[it * 2], 16) shl 4) or Character.digit(hex[it * 2 + 1], 16)).toByte() }
