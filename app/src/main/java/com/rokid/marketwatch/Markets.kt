package com.rokid.marketwatch

/**
 * The markets a user can pick. Exness only lists instrument names, so they are grouped here by name.
 */
enum class MarketGroup(val title: String) {
    INDICES("Indices"),
    COMMODITIES("Commodities"),
    FOREX("Forex"),
    CRYPTO("Crypto"),
    STOCKS("Stocks"),
}

object Markets {
    /** Shown before the user picks their own. */
    val DEFAULT = listOf("USTEC", "US30")
    const val MAX = 8

    private val INDICES = setOf("USTEC", "US30", "US500", "UK100", "DE30", "FR40", "STOXX50", "JP225", "HK50", "AUS200", "IN50", "DXY")
    private val CRYPTO_PREFIX = listOf("BTC", "ETH", "LTC", "BCH", "XRP", "MBT", "TET", "SOL", "ADA", "DOGE", "DOT", "LINK")
    private val COMMODITY_PREFIX = listOf("XAU", "XAG", "XPT", "XPD", "XAL", "XCU", "XNG", "XNI", "XPB", "XZN")

    private val NAMES = mapOf(
        "USTEC" to "NASDAQ 100", "US30" to "DOW JONES 30", "US500" to "S&P 500", "UK100" to "FTSE 100",
        "DE30" to "GERMANY (DAX)", "FR40" to "FRANCE (CAC 40)", "STOXX50" to "EURO STOXX 50", "JP225" to "NIKKEI 225",
        "HK50" to "HANG SENG", "AUS200" to "AUSTRALIA 200", "IN50" to "INDIA 50", "DXY" to "US DOLLAR INDEX",
        "XAUUSD" to "GOLD", "XAGUSD" to "SILVER", "XPTUSD" to "PLATINUM", "XPDUSD" to "PALLADIUM",
        "XCUUSD" to "COPPER", "XNGUSD" to "NATURAL GAS", "USOIL" to "US OIL (WTI)", "UKOIL" to "BRENT OIL",
        "BTCUSD" to "BITCOIN", "ETHUSD" to "ETHEREUM", "LTCUSD" to "LITECOIN", "XRPUSD" to "XRP",
    )

    /** Leveraged duplicates such as USTEC_x100 add nothing for a price display. */
    fun listable(symbol: String) = '_' !in symbol

    fun group(symbol: String): MarketGroup = when {
        symbol in INDICES -> MarketGroup.INDICES
        CRYPTO_PREFIX.any { symbol.startsWith(it) } || symbol.endsWith("USDT") -> MarketGroup.CRYPTO
        COMMODITY_PREFIX.any { symbol.startsWith(it) } || symbol == "USOIL" || symbol == "UKOIL" -> MarketGroup.COMMODITIES
        symbol.length == 6 && symbol.all { it in 'A'..'Z' } -> MarketGroup.FOREX
        else -> MarketGroup.STOCKS
    }

    fun instrument(symbol: String): Instrument {
        val name = NAMES[symbol]
            ?: if (group(symbol) == MarketGroup.FOREX) "${symbol.take(3)}/${symbol.drop(3)}" else symbol
        val code = if (symbol == "USTEC") "US100" else symbol
        return Instrument(code = code, name = name, symbol = symbol)
    }

    /** Picker label: friendly name plus the symbol when they differ. */
    fun label(symbol: String): String {
        val name = instrument(symbol).name
        return if (name == symbol) symbol else "$name  $symbol"
    }
}
