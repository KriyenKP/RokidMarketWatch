package com.rokid.marketwatch

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import com.rokid.marketwatch.exness.Credentials
import com.rokid.marketwatch.exness.ExnessClient
import com.rokid.marketwatch.exness.ExnessException
import com.rokid.marketwatch.exness.Tick
import com.rokid.marketwatch.exness.TickStream
import com.rokid.marketwatch.setup.CredentialStore
import com.rokid.marketwatch.setup.QrScanner
import com.rokid.marketwatch.setup.SetupServer
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var view: MarketView
    private lateinit var store: CredentialStore
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var selected = 0
    private var settings = Settings()

    // Signed in: Exness client, live ticks, chart cache.
    private var client: ExnessClient? = null
    private var ticks: TickStream? = null
    private val cache = HashMap<String, Snapshot>()          // "symbol|timeframe" → snapshot
    private val lastTick = HashMap<String, Tick>()           // symbol → latest tick
    private val prevClose = HashMap<String, Double>()        // symbol → previous daily close
    private var prevCloseAt = 0L
    private var inFlight = false

    // Signed out: one-time setup page for the phone.
    private var setup: SetupServer? = null
    private var scanner: QrScanner? = null
    private var checkingQr = false
    private var askedCamera = false

    // Gesture de-duplication, see dispatchKeyEvent.
    private var gestureConsumed = false
    private var gestureKeyMs = 0L

    private val refreshTick = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, REFRESH_MS)
        }
    }

    /** While signed out: (re)start the setup page once the glasses have a network. */
    private val loginTick = object : Runnable {
        override fun run() {
            if (client == null) startScanner()
            if (client == null && setup?.url == null) startLogin()
            else if (client == null && setup != null && view.login == null) showLogin(setup!!.url!!)
            if (client == null) main.postDelayed(this, LOGIN_RETRY_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The glasses sleep within seconds despite android:keepScreenOn; the window flag holds
        // the display on while this Activity is in front and is released when it stops.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = CredentialStore(this)
        loadPrefs()
        view = MarketView(this).apply {
            selected = this@MainActivity.selected
            settings = this@MainActivity.settings
        }
        setContentView(view)
    }

    override fun onResume() {
        super.onResume()
        val creds = store.load() ?: devCredentials()
        if (creds != null) { restoreSnapshots(); startMarket(creds) } else main.post(loginTick)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(refreshTick)
        main.removeCallbacks(loginTick)
        ticks?.stop(); ticks = null
        stopScanner()
        saveSnapshots()
        // The setup page keeps running while paused: taking the glasses off to scan sleeps the display.
        savePrefs()
    }

    override fun onDestroy() {
        super.onDestroy()
        setup?.stop(); setup = null
        io.shutdownNow()
    }

    /** Debug builds carry the developer's keys from exness.local.properties; release builds have none. */
    private fun devCredentials(): Credentials? {
        if (BuildConfig.DEV_API_KEY.isEmpty()) return null
        val c = Credentials(BuildConfig.DEV_API_KEY, BuildConfig.DEV_API_SECRET, BuildConfig.DEV_ACCOUNT_ID,
            BuildConfig.DEV_GATEWAY.ifEmpty { SetupServer.DEFAULT_GATEWAY })
        return if (c.problem() == null) c else null
    }

    // ---- Signed out: phone setup page ----

    private fun startLogin() {
        client = null
        view.snapshot = null
        val server = SetupServer(this) { creds -> main.post { onLoggedIn(creds) } }
        val url = if (isOnline()) server.start() else null
        if (url == null) {
            view.login = LoginInfo(null, OFFLINE_MSG)
            return
        }
        setup = server
        Log.i(TAG, "setup page at ${url.substringBeforeLast('/')}/…")
        showLogin(url)
    }

    private fun showLogin(url: String) {
        view.snapshot = null
        view.login = LoginInfo(url, null)
    }

    // Camera login: the user shows the QR from the phone setup page (MW1|key|secret|account|gateway).

    private fun startScanner() {
        if (scanner != null || checkingQr) return
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (!askedCamera) { askedCamera = true; requestPermissions(arrayOf(android.Manifest.permission.CAMERA), REQ_CAMERA) }
            return
        }
        scanner = QrScanner(this) { text -> main.post { onQr(text) } }.also { it.start() }
    }

    private fun stopScanner() {
        scanner?.stop(); scanner = null
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED && client == null) startScanner()
    }

    private fun onQr(text: String) {
        if (client != null || checkingQr) return
        val creds = Credentials.fromQr(text)
        if (creds == null) { loginMessage("Not a Market Watch setup code"); return }
        creds.problem()?.let { loginMessage(it); return }
        checkingQr = true
        stopScanner()
        loginMessage("Code read – checking with Exness…")
        io.execute {
            val result = runCatching { ExnessClient(creds).accessPoint() }
            main.post {
                checkingQr = false
                result.onSuccess { onLoggedIn(creds) }.onFailure {
                    Log.w(TAG, "QR credentials rejected", it)
                    loginMessage("Exness rejected the key (${it.message}). Check it on your phone.")
                    if (client == null) startScanner()
                }
            }
        }
    }

    private fun loginMessage(msg: String) {
        view.login = (view.login ?: LoginInfo(setup?.url, null)).copy(message = msg)
    }

    private fun onLoggedIn(creds: Credentials) {
        store.save(creds)
        stopScanner()
        setup?.stop(); setup = null
        main.removeCallbacks(loginTick)
        startMarket(creds)
    }

    private fun logout() {
        ticks?.stop(); ticks = null
        main.removeCallbacks(refreshTick)
        store.clear()
        cache.clear(); lastTick.clear(); prevClose.clear(); prevCloseAt = 0
        getSharedPreferences(SNAPSHOTS, MODE_PRIVATE).edit().clear().apply()
        client = null
        view.menuRow = null
        main.post(loginTick)
    }

    // ---- Signed in: live market ----

    private fun startMarket(creds: Credentials) {
        view.login = null
        val apKey = "ap_${creds.accountId}"
        val c = ExnessClient(creds, getPreferences(MODE_PRIVATE).getString(apKey, null))
        client = c
        // Remember the account's access point so the next launch skips the discovery round trip.
        io.execute { runCatching { c.accessPoint() }.onSuccess { ap -> getPreferences(MODE_PRIVATE).edit().putString(apKey, ap).apply() } }
        restartTicks(c)
        main.removeCallbacks(refreshTick)
        main.post(refreshTick)
    }

    /** (Re)subscribes the live feed to the chosen markets. */
    private fun restartTicks(c: ExnessClient) {
        ticks?.stop()
        ticks = TickStream(c, settings.markets,
            onTick = { t -> main.post { onTick(t) } },
            onState = { connected, error -> main.post { if (client === c) onStreamState(connected, error) } },
        ).also { it.start() }
    }

    private fun onTick(t: Tick) {
        lastTick[t.instrument] = t
        for (tf in Timeframe.entries) {
            val k = "${t.instrument}|${tf.name}"
            cache[k]?.let { cache[k] = it.withTick(t) }
        }
        if (t.instrument == current().symbol) {
            cache[key(current(), settings.timeframe)]?.let { view.snapshot = it }
        }
    }

    private fun onStreamState(connected: Boolean, error: String?) {
        view.status = when {
            !isOnline() -> OFFLINE_MSG
            connected && error == null -> null
            connected -> "Live feed: $error"
            else -> "Live feed reconnecting…"
        }
    }

    /**
     * Reloads chart bars for both instruments (selected first) at the current timeframe, and the
     * previous daily close every few minutes. Candle requests are spaced to respect Exness's limit
     * of 2 per second.
     */
    private fun refresh() {
        val c = client ?: return
        if (inFlight) return
        if (!isOnline()) { view.status = OFFLINE_MSG; return }
        inFlight = true
        view.loading = true
        val tf = settings.timeframe
        val all = markets()
        val order = all.indices.sortedBy { if (it == selected) 0 else 1 }.map { all[it] }
        val wanted = settings.markets
        val needPrev = SystemClock.uptimeMillis() - prevCloseAt > PREV_CLOSE_MS || prevCloseAt == 0L
        // Daily closes: all markets every few minutes, otherwise just newly added ones.
        val prevOrder = if (needPrev) order else order.filter { it.symbol !in prevClose }
        io.execute {
            // Chart bars first (selected instrument first), then the daily closes for the change figure.
            // Requests are spaced to respect the candles limit of 2 per second.
            var first = true
            fun gap() { if (!first) Thread.sleep(CANDLE_GAP_MS); first = false }
            for (inst in order) {
                gap()
                val bars = runCatching { c.candles(inst.symbol, tf.code, CHART_BARS) }
                main.post { onBars(c, inst, tf, bars) }
            }
            for (inst in prevOrder) {
                gap()
                runCatching { c.candles(inst.symbol, "D1", 2) }.onSuccess { d ->
                    if (d.size >= 2) main.post { onPrevClose(inst, d[d.size - 2].close) }
                }
            }
            main.post {
                if (needPrev) prevCloseAt = SystemClock.uptimeMillis()
                inFlight = false
                view.loading = false
                // timeframe or markets changed meanwhile
                if (client === c && (tf != settings.timeframe || wanted != settings.markets)) refresh()
            }
        }
    }

    private fun onPrevClose(inst: Instrument, close: Double) {
        prevClose[inst.symbol] = close
        for (tf in Timeframe.entries) {
            val k = key(inst, tf)
            cache[k]?.let { cache[k] = it.copy(previousClose = close) }
        }
        cache[key(current(), settings.timeframe)]?.let { view.snapshot = it }
    }

    private fun onBars(c: ExnessClient, inst: Instrument, tf: Timeframe, result: Result<List<com.rokid.marketwatch.exness.Bar>>) {
        if (client !== c) return
        val current = inst == current() && tf == settings.timeframe
        result.onSuccess { bars ->
            Log.d(TAG, "bars ${inst.symbol} ${tf.code}: ${bars.size}")
            val snap = Snapshot.from(inst, tf, bars, lastTick[inst.symbol], prevClose[inst.symbol] ?: cache[key(inst, tf)]?.previousClose ?: Double.NaN)
            cache[key(inst, tf)] = snap
            if (current) view.snapshot = snap
        }.onFailure {
            Log.w(TAG, "candles ${inst.symbol} ${tf.code} failed", it)
            // A stale saved access point would fail every time; forget it so the next launch rediscovers.
            if (!(it is ExnessException && it.httpCode in listOf(401, 403))) getPreferences(MODE_PRIVATE).edit()
                .remove("ap_${c.creds.accountId}").apply()
            if (current) view.status = when {
                it is ExnessException && it.httpCode in listOf(401, 403) ->
                    "Exness rejected the key – Account › Log out to reconnect"
                else -> "Update failed: ${it.message ?: it.javaClass.simpleName}"
            }
        }
    }

    // ---- Input ----

    /**
     * Rokid temple touchpad (ROKID,PSOC-TP-R) input, as observed on this hardware:
     * - every touch starts with KEYCODE_NOTIFICATION;
     * - swipe: then a burst of arrows within ~100 ms (e.g. RIGHT, RIGHT, DOWN) — first one counts;
     * - tap: then ENTER when the finger lifts, ~0.5 s after the touch;
     * - long press: NOTIFICATION only; the system uses it for voice input, so the app ignores it;
     * - double tap: delivered by firmware as BACK.
     * Handled here, before the view hierarchy, so focus navigation never sees the arrows.
     *
     * Main screen: swipe = switch index, tap = open options, double tap = exit.
     * Options menu: swipe = move between rows, tap = change value, double tap = close.
     * Login screen: double tap = exit; other gestures do nothing.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        if (down) Log.d(TAG, "key ${KeyEvent.keyCodeToString(keyCode)} repeat=${event.repeatCount}")

        if (keyCode == KeyEvent.KEYCODE_BACK && picker != null) {
            if (!down) pickerBack()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && view.menuRow != null) {
            if (!down) closeMenu()
            return true
        }
        if (keyCode !in HANDLED) return super.dispatchKeyEvent(event)
        if (!down || event.repeatCount > 0) return true

        if (keyCode == KeyEvent.KEYCODE_NOTIFICATION) {
            gestureConsumed = false // start of a new gesture; also keeps the shade closed
            return true
        }
        if (!claimGesture() || client == null) return true

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> onTap()
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP -> navigate(1)
            else -> navigate(-1)
        }
        return true
    }

    private fun navigate(delta: Int) {
        when {
            picker != null -> pickerMove(delta)
            view.menuRow != null -> moveMenu(delta)
            else -> switchBy(delta)
        }
    }

    /** True for the first key of a gesture; later keys within the window are its release. */
    private fun claimGesture(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (gestureConsumed && now - gestureKeyMs < GESTURE_WINDOW_MS) return false
        gestureConsumed = true
        gestureKeyMs = now
        return true
    }

    private fun onTap() {
        if (picker != null) { pickerTap(); return }
        val row = view.menuRow
        when (row) {
            null -> view.menuRow = MenuRow.TIMEFRAME
            MenuRow.MARKETS -> openPicker()
            MenuRow.ACCOUNT -> logout()
            else -> applySettings(row.next(settings))
        }
    }

    private fun closeMenu() {
        view.menuRow = null
        savePrefs()
    }

    private fun moveMenu(delta: Int) {
        val rows = MenuRow.entries
        val cur = view.menuRow ?: return
        view.menuRow = rows[(cur.ordinal + delta).mod(rows.size)]
    }

    private fun applySettings(new: Settings) {
        val tfChanged = new.timeframe != settings.timeframe
        settings = new
        view.settings = new
        if (tfChanged) {
            view.snapshot = cache[key(current(), new.timeframe)]
            refresh()
        }
    }

    private fun switchBy(delta: Int) {
        selected = (selected + delta).mod(settings.markets.size)
        view.selected = selected
        view.snapshot = cache[key(current(), settings.timeframe)] // prefetched, so usually instant
        view.status = if (isOnline()) null else OFFLINE_MSG
    }

    // ---- Market picker (Options › Markets) ----

    /** Picker state: the markets being chosen, which list is open, and the cursor. */
    private class Picker(
        val chosen: MutableList<String>,
        var group: MarketGroup? = null,   // a group's list is open
        var mine: Boolean = false,        // "My markets" is open
        var cursor: Int = 0,
        var topCursor: Int = 0,
        var message: String? = null,
    )

    private var picker: Picker? = null
    /** Every instrument on the account, loaded once (cached in prefs). */
    private var allMarkets: List<String>? = null

    private fun openPicker() {
        picker = Picker(settings.markets.toMutableList())
        if (allMarkets == null) {
            allMarkets = getPreferences(MODE_PRIVATE).getString(KEY_ALL_MARKETS, null)?.split(',')?.filter { it.isNotBlank() }
        }
        val c = client
        if (allMarkets == null && c != null) {
            io.execute {
                val result = runCatching { c.instruments().filter(Markets::listable) }
                main.post {
                    result.onSuccess {
                        allMarkets = it
                        getPreferences(MODE_PRIVATE).edit().putString(KEY_ALL_MARKETS, it.joinToString(",")).apply()
                    }.onFailure { picker?.message = "Could not load markets: ${it.message}" }
                    renderPicker()
                }
            }
        }
        renderPicker()
    }

    private fun pickerItems(p: Picker): List<String> = when {
        p.mine -> p.chosen
        p.group != null -> allMarkets.orEmpty().filter { Markets.group(it) == p.group }.sortedBy { Markets.label(it) }
        else -> emptyList()
    }

    private fun pickerRowCount(p: Picker) = if (p.mine || p.group != null) pickerItems(p).size else 1 + MarketGroup.entries.size

    private fun pickerMove(delta: Int) {
        val p = picker ?: return
        val n = pickerRowCount(p)
        if (n > 0) p.cursor = (p.cursor + delta).mod(n)
        p.message = null
        renderPicker()
    }

    private fun pickerTap() {
        val p = picker ?: return
        p.message = null
        if (!p.mine && p.group == null) {
            p.topCursor = p.cursor
            if (p.cursor == 0) p.mine = true
            else if (allMarkets != null) p.group = MarketGroup.entries[p.cursor - 1]
            else p.message = "Still loading markets…"
            if (p.mine || p.group != null) p.cursor = 0
        } else {
            val sym = pickerItems(p).getOrNull(p.cursor) ?: return
            when {
                sym in p.chosen && p.chosen.size == 1 -> p.message = "Keep at least one market"
                sym in p.chosen -> {
                    p.chosen.remove(sym)
                    if (p.mine) p.cursor = p.cursor.coerceAtMost(p.chosen.size - 1)
                }
                p.chosen.size >= Markets.MAX -> p.message = "Up to ${Markets.MAX} markets: remove one first"
                else -> p.chosen.add(sym)
            }
        }
        renderPicker()
    }

    /** Double tap: back to the group list, or close the picker and apply the choice. */
    private fun pickerBack() {
        val p = picker ?: return
        if (p.mine || p.group != null) {
            p.mine = false; p.group = null; p.cursor = p.topCursor; p.message = null
            renderPicker()
            return
        }
        picker = null
        view.picker = null
        if (p.chosen != settings.markets) applyMarkets(p.chosen.toList())
    }

    private fun applyMarkets(markets: List<String>) {
        val keep = current().symbol
        settings = settings.copy(markets = markets)
        view.settings = settings
        selected = markets.indexOf(keep).takeIf { it >= 0 } ?: 0
        view.selected = selected
        view.snapshot = cache[key(current(), settings.timeframe)]
        savePrefs()
        client?.let { restartTicks(it); refresh() }
    }

    private fun renderPicker() {
        val p = picker ?: return
        val all = allMarkets
        view.picker = when {
            p.mine -> PickerInfo("MY MARKETS", p.chosen.map { PickerRow(Markets.label(it), "✓", on = true) },
                p.cursor, "Swipe: move · Tap: remove · 2×Tap: back", p.message)
            p.group != null -> {
                val g = p.group!!
                val items = pickerItems(p)
                PickerInfo(g.title.uppercase(), items.map { val on = it in p.chosen; PickerRow(Markets.label(it), if (on) "✓" else "", on) },
                    p.cursor, "Swipe: move · Tap: add/remove · 2×Tap: back",
                    p.message ?: if (items.isEmpty()) "None on this account" else null)
            }
            else -> {
                val rows = listOf(PickerRow("My markets", "${p.chosen.size} ›", on = true)) +
                    MarketGroup.entries.map { g ->
                        val inGroup = all?.count { Markets.group(it) == g }
                        val picked = p.chosen.count { Markets.group(it) == g }
                        PickerRow(g.title, if (inGroup == null) "…" else "$inGroup ›", on = picked > 0)
                    }
                PickerInfo("MARKETS", rows, p.cursor, "Swipe: move · Tap: open · 2×Tap: done",
                    p.message ?: if (all == null) "Loading markets…" else null)
            }
        }
    }

    // ---- Helpers ----

    private fun markets() = settings.markets.map(Markets::instrument)
    private fun current() = markets()[selected.coerceIn(settings.markets.indices)]

    private fun key(inst: Instrument, tf: Timeframe) = "${inst.symbol}|${tf.name}"

    /** Last charts seen, so the next launch shows something at once (marked as old) while fresh data loads. */
    private fun saveSnapshots() {
        if (client == null) return
        val arr = org.json.JSONArray()
        cache.values.forEach { arr.put(it.toJson()) }
        getSharedPreferences(SNAPSHOTS, MODE_PRIVATE).edit().putString("all", arr.toString()).apply()
    }

    private fun restoreSnapshots() {
        if (cache.isNotEmpty()) return
        val text = getSharedPreferences(SNAPSHOTS, MODE_PRIVATE).getString("all", null) ?: return
        runCatching {
            val arr = org.json.JSONArray(text)
            for (i in 0 until arr.length()) Snapshot.fromJson(arr.getJSONObject(i))?.let { cache[key(it.instrument, it.timeframe)] = it }
        }
        cache[key(current(), settings.timeframe)]?.let { view.snapshot = it }
    }

    private fun loadPrefs() {
        val p = getPreferences(MODE_PRIVATE)
        val markets = p.getString("markets", null)?.split(',')?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
            ?: Markets.DEFAULT
        selected = p.getInt(KEY_SELECTED, 0).coerceIn(markets.indices)
        settings = Settings(
            markets = markets,
            timeframe = enumOr(p.getString("timeframe", null), Timeframe.M5),
            fit = enumOr(p.getString("fit", null), ScreenFit.P80),
            position = enumOr(p.getString("position", null), Position.TOP),
        )
    }

    private fun savePrefs() {
        getPreferences(MODE_PRIVATE).edit()
            .putInt(KEY_SELECTED, selected)
            .putString("timeframe", settings.timeframe.name)
            .putString("fit", settings.fit.name)
            .putString("position", settings.position.name)
            .putString("markets", settings.markets.joinToString(","))
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: default

    private fun isOnline(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    companion object {
        private const val TAG = "MarketWatch"
        private const val KEY_SELECTED = "selected"
        private const val SNAPSHOTS = "snapshots"
        private const val KEY_ALL_MARKETS = "all_markets"
        private const val REQ_CAMERA = 1
        private const val OFFLINE_MSG = "No internet – connect glasses to Wi-Fi"
        /** Chart bars reload; live prices come from the tick stream in between. */
        private const val REFRESH_MS = 15_000L
        private const val PREV_CLOSE_MS = 5 * 60_000L
        private const val CANDLE_GAP_MS = 600L
        private const val LOGIN_RETRY_MS = 5_000L
        /** Must outlast the touchpad's press-to-release gap (observed up to ~860 ms). */
        private const val GESTURE_WINDOW_MS = 900L
        private val HANDLED = setOf(
            KeyEvent.KEYCODE_NOTIFICATION,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
        )
    }
}
