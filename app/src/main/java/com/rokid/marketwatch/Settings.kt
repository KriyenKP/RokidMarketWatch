package com.rokid.marketwatch

/** Bar interval of the chart; [code] is the Exness candle timeframe. */
enum class Timeframe(val label: String, val code: String) {
    M1("1m", "M1"),
    M5("5m", "M5"),
    M15("15m", "M15"),
    M30("30m", "M30"),
    H1("1h", "H1"),
    H4("4h", "H4"),
}

/** Bars shown on the chart, whatever the interval. */
const val CHART_BARS = 120

/** How much of the screen height the content uses (the glasses' optics can crop the bottom). */
enum class ScreenFit(val label: String, val fraction: Float) {
    P60("60%", 0.60f),
    P70("70%", 0.70f),
    P80("80%", 0.80f),
    P90("90%", 0.90f),
    P100("100%", 1.00f),
}

/** Where the content sits vertically when it is shorter than the screen. */
enum class Position(val label: String, val bias: Float) {
    TOP("Top", 0f),
    MIDDLE("Middle", 0.5f),
    BOTTOM("Bottom", 1f),
}

data class Settings(
    val timeframe: Timeframe = Timeframe.M5,
    val fit: ScreenFit = ScreenFit.P80,
    val position: Position = Position.TOP,
    /** Exness symbols shown as tabs, in order. */
    val markets: List<String> = Markets.DEFAULT,
)

/** Rows of the options menu. */
enum class MenuRow(val title: String) {
    TIMEFRAME("Timeframe"),
    MARKETS("Markets"),
    HEIGHT("Screen height"),
    POSITION("Position"),
    ACCOUNT("Account");

    fun value(s: Settings) = when (this) {
        TIMEFRAME -> s.timeframe.label
        MARKETS -> "${s.markets.size} chosen"
        HEIGHT -> s.fit.label
        POSITION -> s.position.label
        ACCOUNT -> "Log out"
    }

    /** The settings with this row's value advanced by one (wrapping). */
    fun next(s: Settings) = when (this) {
        TIMEFRAME -> s.copy(timeframe = s.timeframe.cycle())
        MARKETS -> s // handled by the activity (opens the market picker)
        HEIGHT -> s.copy(fit = s.fit.cycle())
        POSITION -> s.copy(position = s.position.cycle())
        ACCOUNT -> s // handled by the activity (logs out)
    }
}

private inline fun <reified E : Enum<E>> E.cycle(): E {
    val all = enumValues<E>()
    return all[(ordinal + 1) % all.size]
}
