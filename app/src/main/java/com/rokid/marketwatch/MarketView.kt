package com.rokid.marketwatch

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen market display for the glasses. Black is transparent on the waveguide,
 * so everything is drawn as light-on-black with no filled backgrounds except highlights.
 */
class MarketView(context: Context) : View(context) {

    var selected = 0
        set(value) { field = value; invalidate() }
    var snapshot: Snapshot? = null
        set(value) { field = value; invalidate() }
    var status: String? = null
        set(value) { field = value; invalidate() }
    var loading = false
        set(value) { field = value; invalidate() }
    var settings = Settings()
        set(value) { field = value; invalidate() }
    /** Highlighted row of the options menu, or null when the menu is closed. */
    var menuRow: MenuRow? = null
        set(value) { field = value; invalidate() }
    /** When set, the market picker is shown over everything else. */
    var picker: PickerInfo? = null
        set(value) { field = value; invalidate() }
    /** When set, the login (QR) screen is shown instead of prices. */
    var login: LoginInfo? = null
        set(value) { field = value; invalidate() }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    private val bright = 0xFF7CFF9A.toInt()
    private val mid = 0xFFB0B0B0.toInt()
    private val dim = 0xFF5A5A5A.toInt()
    private val up = 0xFF4CFF7A.toInt()
    private val down = 0xFFFF5A5A.toInt()

    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dash = DashPathEffect(floatArrayOf(dp(4f), dp(4f)), 0f)

    private val formats = (0..5).map { DecimalFormat(if (it == 0) "#,##0" else "#,##0." + "0".repeat(it)) }
    /** Set per frame from the shown market's decimals (5 for EUR/USD, 2 for indices). */
    private var priceFmt = formats[2]

    private fun markets() = settings.markets.map(Markets::instrument)
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val clockFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xFF000000.toInt())
        val w = width.toFloat()
        val pad = dp(2f)

        // Content block sized to the chosen share of the screen height (the optics can crop the
        // bottom); the chart takes whatever the header and footer leave. Position places it.
        val h = height * settings.fit.fraction
        val top = (height - h) * settings.position.bias
        canvas.save()
        canvas.translate(0f, top)
        login?.let { drawLogin(canvas, w, h, pad, it) } ?: drawContent(canvas, w, h, pad)
        canvas.restore()

        menuRow?.let { drawMenu(canvas, w, height.toFloat(), it) }
        picker?.let { drawPicker(canvas, w, height.toFloat(), it) }
    }

    private fun drawContent(canvas: Canvas, w: Float, h: Float, pad: Float) {
        var y = pad
        y = drawTabs(canvas, pad, y, w - pad)
        val current = markets().getOrNull(selected)
        val snap = snapshot?.takeIf {
            it.instrument == current && it.timeframe == settings.timeframe
        }
        priceFmt = formats[snap?.digits ?: 2]

        if (snap == null) {
            label(canvas, "${current?.name ?: ""} · ${settings.timeframe.label}", w / 2, h / 2 - dp(16f), 16f, mid, center = true)
            label(canvas, status ?: if (loading) "Loading…" else "No data", w / 2, h / 2 + dp(12f), 14f, mid, center = true)
            drawFooter(canvas, w, h, pad, null)
            return
        }

        // Compact header so the chart gets the screen: price + day change, then sell / buy.
        y += dp(6f)
        label(canvas, priceFmt.format(snap.last), pad, y + dp(22f), 22f, 0xFFFFFFFF.toInt(), bold = true)
        val chg = snap.change
        if (snap.hasDayChange) {
            val arrow = if (chg >= 0) "▲" else "▼"
            label(canvas, "$arrow ${sign(chg)}${priceFmt.format(kotlin.math.abs(chg))} (${sign(chg)}${"%.2f".format(kotlin.math.abs(snap.changePct))}%)",
                w - pad, y + dp(22f), 13f, if (chg >= 0) up else down, bold = true, right = true)
        }
        y += dp(28f)
        label(canvas, "SELL ${priceFmt.format(snap.sell)}", pad, y + dp(14f), 13f, down, bold = true)
        label(canvas, "BUY ${priceFmt.format(snap.buy)}", w - pad, y + dp(14f), 13f, up, bold = true, right = true)
        y += dp(24f)

        // Chart (leaves room under it for the time axis)
        val chart = RectF(pad, y, w - pad, h - dp(FOOTER_DP))
        drawChart(canvas, chart, snap)

        drawFooter(canvas, w, h, pad, snap)
    }

    private fun drawTabs(canvas: Canvas, left: Float, top: Float, right: Float): Float {
        val tabH = dp(24f)
        // timeframe badge on the right of the tabs
        val badgeW = dp(40f)
        val badge = RectF(right - badgeW, top, right, top + tabH)
        stroke.color = mid; stroke.strokeWidth = dp(1.5f); stroke.pathEffect = null
        canvas.drawRoundRect(badge, dp(6f), dp(6f), stroke)
        label(canvas, settings.timeframe.label, badge.centerX(), badge.centerY() + dp(5f), 13f,
            0xFFFFFFFF.toInt(), bold = true, center = true)
        @Suppress("NAME_SHADOWING") val right = right - badgeW - dp(6f)
        // Up to three tabs: all of them, or the selected one with its neighbours (swipe wraps around).
        val all = markets()
        val n = all.size
        val shown = if (n <= 3) all.indices.toList() else listOf((selected - 1).mod(n), selected, (selected + 1).mod(n))
        val tabW = (right - left) / shown.size
        shown.forEachIndexed { slot, i ->
            val inst = all[i]
            val r = RectF(left + slot * tabW + dp(2f), top, left + (slot + 1) * tabW - dp(2f), top + tabH)
            val sel = i == selected
            if (sel) {
                fill.color = bright
                canvas.drawRoundRect(r, dp(6f), dp(6f), fill)
            } else {
                stroke.color = dim; stroke.strokeWidth = dp(1.5f); stroke.pathEffect = null
                canvas.drawRoundRect(r, dp(6f), dp(6f), stroke)
            }
            label(canvas, inst.code, r.centerX(), r.centerY() + dp(5f), 14f,
                if (sel) 0xFF000000.toInt() else mid, bold = true, center = true)
        }
        if (n > 3) {
            // position dots: which of the chosen markets is showing
            val gap = dp(7f)
            var x = (left + right) / 2 - gap * (n - 1) / 2
            for (i in 0 until n) {
                fill.color = if (i == selected) bright else dim
                canvas.drawCircle(x, top + tabH + dp(3.5f), dp(if (i == selected) 2f else 1.5f), fill)
                x += gap
            }
        }
        return top + tabH
    }


    private fun drawChart(canvas: Canvas, r: RectF, snap: Snapshot) {
        val closes = snap.closes
        if (closes.size < 2) {
            label(canvas, "No chart data", r.centerX(), r.centerY(), 14f, mid, center = true)
            return
        }
        // Price-tag gutter sized to the actual label instead of a fixed width, so the plot gets the rest.
        text.textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics)
        text.typeface = Typeface.DEFAULT_BOLD
        val plotRight = r.right - (text.measureText(priceFmt.format(maxOf(snap.buy, closes.max()))) + dp(8f))
        // Scale to today's prices only; including a distant previous close flattens the line.
        var lo = minOf(closes.min(), snap.sell)
        var hi = maxOf(closes.max(), snap.buy)
        // Headroom relative to the range (or to the price when flat), so forex at 0.9 and indices at 26,000 both fit.
        val padV = if (hi > lo) (hi - lo) * 0.08 else kotlin.math.abs(hi) * 1e-4 + 1e-9
        lo -= padV; hi += padV
        fun yOf(v: Double) = (r.bottom - (v - lo) / (hi - lo) * r.height()).toFloat()
        fun xOf(i: Int) = r.left + i.toFloat() / (closes.size - 1) * (plotRight - r.left)

        // frame
        stroke.color = dim; stroke.strokeWidth = dp(1f); stroke.pathEffect = null
        canvas.drawLine(r.left, r.bottom, plotRight, r.bottom, stroke)

        // previous close (1D only): dotted line if in range, otherwise an off-chart marker
        val pc = snap.previousClose
        // Previous-close line and day-change colouring only make sense on the short intervals.
        val intraday = snap.timeframe.ordinal <= Timeframe.M30.ordinal
        if (!intraday || !snap.hasDayChange) {
            // no PC marker on multi-day charts or before the previous close is known
        } else if (pc in lo..hi) {
            stroke.color = dim; stroke.pathEffect = dash
            val pcY = yOf(pc)
            canvas.drawLine(r.left, pcY, plotRight, pcY, stroke)
            label(canvas, "PC", r.left + dp(2f), pcY - dp(3f), 10f, dim)
        } else {
            val above = pc > hi
            label(canvas, "${if (above) "▲" else "▼"} PC ${priceFmt.format(pc)}", r.left + dp(2f),
                if (above) r.top + dp(10f) else r.bottom - dp(4f), 10f, mid)
        }

        // area + line
        // colour by today's change on 1D, by the change across the window otherwise
        val rising = if (intraday) snap.change >= 0 else closes.last() >= closes.first()
        val lineCol = if (rising) up else down
        val path = Path()
        closes.forEachIndexed { i, v -> if (i == 0) path.moveTo(xOf(i), yOf(v)) else path.lineTo(xOf(i), yOf(v)) }
        val area = Path(path).apply {
            lineTo(xOf(closes.size - 1), r.bottom); lineTo(xOf(0), r.bottom); close()
        }
        fill.shader = LinearGradient(0f, r.top, 0f, r.bottom,
            (lineCol and 0x00FFFFFF) or 0x55000000, lineCol and 0x00FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawPath(area, fill)
        fill.shader = null
        stroke.pathEffect = null; stroke.color = lineCol; stroke.strokeWidth = dp(2f)
        canvas.drawPath(path, stroke)

        // buy / sell levels with right-hand price tags
        priceLine(canvas, r.left, plotRight, r.right, yOf(snap.buy), snap.buy, up, above = true)
        priceLine(canvas, r.left, plotRight, r.right, yOf(snap.sell), snap.sell, down, above = false)

        // last point marker
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(xOf(closes.size - 1), yOf(closes.last()), dp(3.5f), fill)

        // high / low at their actual levels, skipped where they'd collide with the buy/sell tags
        val tagZone = (yOf(snap.buy) - dp(16f))..(yOf(snap.sell) + dp(16f))
        for (v in listOf(closes.max(), closes.min())) {
            val ly = yOf(v) + dp(4f)
            if (ly - dp(5f) !in tagZone && ly + dp(5f) !in tagZone) {
                label(canvas, priceFmt.format(v), plotRight + dp(4f), ly, 10f, mid)
            }
        }

        // time axis
        val spanSec = snap.times.last() - snap.times.first()
        val axisFmt = if (spanSec <= 20 * 3600) timeFmt else dateFmt
        val t0 = axisFmt.format(Date(snap.times.first() * 1000))
        val t1 = axisFmt.format(Date(snap.times.last() * 1000))
        label(canvas, t0, r.left, r.bottom + dp(13f), 10f, dim)
        label(canvas, t1, plotRight, r.bottom + dp(13f), 10f, dim, right = true)
    }

    private fun priceLine(canvas: Canvas, left: Float, plotRight: Float, right: Float, y: Float,
                          price: Double, color: Int, above: Boolean) {
        stroke.color = color; stroke.strokeWidth = dp(1.2f); stroke.pathEffect = dash
        canvas.drawLine(left, y, plotRight, y, stroke)
        stroke.pathEffect = null
        // tag; nudge buy up and sell down so they don't overlap when the spread is tiny
        val tagH = dp(16f)
        val cy = if (above) y - tagH / 2 else y + tagH / 2
        val tag = RectF(plotRight + dp(2f), cy - tagH / 2, right, cy + tagH / 2)
        fill.color = color
        canvas.drawRoundRect(tag, dp(3f), dp(3f), fill)
        label(canvas, priceFmt.format(price), tag.centerX(), tag.bottom - dp(4f), 10f,
            0xFF000000.toInt(), bold = true, center = true)
    }

    private fun drawFooter(canvas: Canvas, w: Float, h: Float, pad: Float, snap: Snapshot?) {
        val info = when {
            snap == null -> ""
            else -> "${snap.instrument.symbol} ${clockFmt.format(Date(snap.marketTime * 1000))}${age(snap)} · spread ${priceFmt.format(snap.spread)}" +
                (if (loading) " · updating…" else "") + (status?.let { " · $it" } ?: "")
        }
        label(canvas, if (info.isEmpty()) HINT else "$info · $HINT", w / 2, h - dp(5f), 10f, mid, center = true)
    }

    /**
     * Login: primarily, look at the QR shown by the phone setup page (the camera scans it). Fallback: a short
     * link to type into a phone on the same Wi-Fi, which opens the glasses' own one-time setup page.
     */
    private fun drawLogin(canvas: Canvas, w: Float, h: Float, pad: Float, info: LoginInfo) {
        var y = pad + dp(22f)
        label(canvas, "CONNECT EXNESS", w / 2, y, 16f, bright, bold = true, center = true)
        y += dp(46f)
        label(canvas, "Look at the setup QR", w / 2, y, 22f, 0xFFFFFFFF.toInt(), bold = true, center = true)
        y += dp(26f)
        label(canvas, "made on your phone at", w / 2, y, 13f, mid, center = true)
        y += dp(22f)
        label(canvas, "kriyenkp.github.io/market-watch-setup", w / 2, y, 15f, bright, bold = true, center = true)
        y += dp(20f)
        label(canvas, "Turn the phone's brightness up", w / 2, y, 13f, mid, center = true)
        info.message?.let {
            y += dp(34f)
            label(canvas, it, w / 2, y, 13f, if (it.startsWith("Code read")) bright else down, bold = true, center = true)
        }
        val url = info.url ?: return
        // Fallback, kept small at the bottom.
        var by = h - dp(78f)
        label(canvas, "No QR? On a phone on the same Wi-Fi open:", w / 2, by, 11f, dim, center = true)
        by += dp(26f)
        label(canvas, url.removePrefix("http://"), w / 2, by, 18f, mid, bold = true, center = true)
    }

    /** Options overlay: a centred panel listing each setting, the highlighted row boxed. */
    private fun drawMenu(canvas: Canvas, w: Float, h: Float, current: MenuRow) {
        val rows = MenuRow.entries
        val rowH = dp(44f)
        val panelH = dp(48f) + rows.size * rowH + dp(40f)
        val panel = RectF(dp(16f), (h - panelH) / 2, w - dp(16f), (h + panelH) / 2)
        fill.color = 0xFF000000.toInt()
        canvas.drawRoundRect(panel, dp(10f), dp(10f), fill)
        stroke.color = bright; stroke.strokeWidth = dp(2f); stroke.pathEffect = null
        canvas.drawRoundRect(panel, dp(10f), dp(10f), stroke)
        label(canvas, "OPTIONS", panel.centerX(), panel.top + dp(30f), 16f, bright, bold = true, center = true)

        var y = panel.top + dp(48f)
        for (row in rows) {
            val r = RectF(panel.left + dp(10f), y, panel.right - dp(10f), y + rowH - dp(6f))
            val sel = row == current
            if (sel) {
                fill.color = bright
                canvas.drawRoundRect(r, dp(6f), dp(6f), fill)
            }
            val fg = if (sel) 0xFF000000.toInt() else mid
            label(canvas, row.title, r.left + dp(10f), r.centerY() + dp(6f), 16f, fg, bold = sel)
            label(canvas, "‹ ${row.value(settings)} ›", r.right - dp(10f), r.centerY() + dp(6f), 16f,
                if (sel) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(), bold = true, right = true)
            y += rowH
        }
        label(canvas, "Swipe: move · Tap: change · 2×Tap: close", panel.centerX(), panel.bottom - dp(14f),
            11f, mid, center = true)
    }

    /** Market picker: a scrolling list with the cursor row highlighted. */
    private fun drawPicker(canvas: Canvas, w: Float, h: Float, p: PickerInfo) {
        fill.color = 0xFF000000.toInt()
        canvas.drawRect(0f, 0f, w, h, fill)
        val ph = h * settings.fit.fraction
        val top = (h - ph) * settings.position.bias
        val panel = RectF(dp(6f), top + dp(6f), w - dp(6f), top + ph - dp(6f))
        stroke.color = bright; stroke.strokeWidth = dp(2f); stroke.pathEffect = null
        canvas.drawRoundRect(panel, dp(10f), dp(10f), stroke)
        label(canvas, p.title, panel.left + dp(14f), panel.top + dp(28f), 16f, bright, bold = true)
        if (p.rows.isNotEmpty()) label(canvas, "${p.cursor + 1}/${p.rows.size}", panel.right - dp(14f), panel.top + dp(28f), 12f, mid, right = true)

        val listTop = panel.top + dp(40f)
        val listBottom = panel.bottom - dp(46f)
        val rowH = dp(36f)
        val visible = ((listBottom - listTop) / rowH).toInt().coerceAtLeast(1)
        val first = (p.cursor - visible / 2).coerceIn(0, (p.rows.size - visible).coerceAtLeast(0))
        var y = listTop
        for (i in first until minOf(p.rows.size, first + visible)) {
            val row = p.rows[i]
            val r = RectF(panel.left + dp(8f), y, panel.right - dp(8f), y + rowH - dp(4f))
            val sel = i == p.cursor
            if (sel) { fill.color = bright; canvas.drawRoundRect(r, dp(6f), dp(6f), fill) }
            val fg = if (sel) 0xFF000000.toInt() else if (row.on) 0xFFFFFFFF.toInt() else mid
            label(canvas, row.label, r.left + dp(10f), r.centerY() + dp(5f), 14f, fg, bold = sel || row.on)
            label(canvas, row.value, r.right - dp(10f), r.centerY() + dp(5f), 14f,
                if (sel) 0xFF000000.toInt() else if (row.on) bright else dim, bold = true, right = true)
            y += rowH
        }
        p.message?.let { label(canvas, it, panel.centerX(), panel.bottom - dp(32f), 12f, 0xFFFFFFFF.toInt(), bold = true, center = true) }
        label(canvas, p.hint, panel.centerX(), panel.bottom - dp(14f), 11f, mid, center = true)
    }

    private companion object {
        /** Time-axis labels under the chart plus the one-line footer. */
        const val FOOTER_DP = 34f
        const val HINT = "Tap: options"
    }

    private fun sign(v: Double) = if (v >= 0) "+" else "-"

    /** " (45s old)" when the latest price is noticeably behind the clock (stream down, market closed), else "". */
    private fun age(snap: Snapshot): String {
        val sec = System.currentTimeMillis() / 1000 - snap.marketTime
        return when {
            sec < 15 -> ""
            sec < 120 -> " (${sec}s old)"
            sec < 7200 -> " (${sec / 60}m old)"
            else -> " (${sec / 3600}h old)"
        }
    }

    private fun label(canvas: Canvas, s: String, x: Float, y: Float, sizeSp: Float, color: Int,
                      bold: Boolean = false, center: Boolean = false, right: Boolean = false) {
        text.color = color
        text.textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, sizeSp, resources.displayMetrics)
        text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        text.textAlign = when {
            center -> Paint.Align.CENTER
            right -> Paint.Align.RIGHT
            else -> Paint.Align.LEFT
        }
        canvas.drawText(s, x, y, text)
    }
}

/** Login screen state: the setup URL and a status/error line. */
data class LoginInfo(val url: String?, val message: String?)

/** One line of the market picker: [value] is shown on the right (a count, ✓, or ›). */
data class PickerRow(val label: String, val value: String, val on: Boolean = false)

/** What the market picker shows; built by the activity. */
data class PickerInfo(
    val title: String,
    val rows: List<PickerRow>,
    val cursor: Int,
    val hint: String,
    val message: String? = null,
)
