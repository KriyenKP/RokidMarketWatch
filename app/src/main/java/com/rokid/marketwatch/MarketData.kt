package com.rokid.marketwatch

import com.rokid.marketwatch.exness.Bar
import com.rokid.marketwatch.exness.Tick

/** An instrument the app can display; [symbol] is the Exness instrument name. */
data class Instrument(val code: String, val name: String, val symbol: String)

val INSTRUMENTS = listOf(
    Instrument(code = "US100", name = "NASDAQ 100", symbol = "USTEC"),
    Instrument(code = "US30", name = "DOW JONES 30", symbol = "US30"),
)

/**
 * What the screen shows for one instrument and timeframe: live bid/ask from the tick stream,
 * bid-close bars for the chart, and yesterday's close for the day change (NaN until known).
 */
data class Snapshot(
    val instrument: Instrument,
    val timeframe: Timeframe,
    val bid: Double,
    val ask: Double,
    val previousClose: Double,
    val times: LongArray,     // bar start, epoch seconds
    val closes: DoubleArray,  // bid closes
    val marketTime: Long,     // epoch seconds of the latest price
) {
    val last get() = bid
    val sell get() = bid
    val buy get() = ask
    val spread get() = ask - bid
    val hasDayChange get() = !previousClose.isNaN()
    val change get() = if (hasDayChange) bid - previousClose else 0.0
    val changePct get() = if (hasDayChange && previousClose != 0.0) change / previousClose * 100 else 0.0

    /** Applies a live tick: new bid/ask, and the newest bar's close follows the bid. */
    fun withTick(t: Tick): Snapshot {
        val c = closes.copyOf()
        if (c.isNotEmpty()) c[c.size - 1] = t.bid
        return copy(bid = t.bid, ask = t.ask, marketTime = t.time, closes = c)
    }

    fun toJson(): org.json.JSONObject = org.json.JSONObject()
        .put("symbol", instrument.symbol).put("tf", timeframe.name)
        .put("bid", bid).put("ask", ask).put("prev", if (hasDayChange) previousClose else null)
        .put("at", marketTime)
        .put("times", org.json.JSONArray(times.toList())).put("closes", org.json.JSONArray(closes.toList()))

    companion object {
        fun from(inst: Instrument, tf: Timeframe, bars: List<Bar>, tick: Tick?, previousClose: Double): Snapshot {
            val lastClose = bars.lastOrNull()?.close ?: Double.NaN
            val base = Snapshot(
                instrument = inst, timeframe = tf,
                bid = lastClose, ask = lastClose, previousClose = previousClose,
                times = bars.map { it.time }.toLongArray(),
                closes = bars.map { it.close }.toDoubleArray(),
                marketTime = bars.lastOrNull()?.time ?: 0,
            )
            return if (tick != null) base.withTick(tick) else base
        }

        /** Restores a snapshot saved by [toJson]; null if it no longer matches an instrument or timeframe. */
        fun fromJson(o: org.json.JSONObject): Snapshot? = runCatching {
            val inst = INSTRUMENTS.first { it.symbol == o.getString("symbol") }
            val t = o.getJSONArray("times"); val c = o.getJSONArray("closes")
            Snapshot(inst, Timeframe.valueOf(o.getString("tf")), o.getDouble("bid"), o.getDouble("ask"),
                o.optDouble("prev", Double.NaN), LongArray(t.length()) { t.getLong(it) },
                DoubleArray(c.length()) { c.getDouble(it) }, o.getLong("at"))
        }.getOrNull()
    }
}
