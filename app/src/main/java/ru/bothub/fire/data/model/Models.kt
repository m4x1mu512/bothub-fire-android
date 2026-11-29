package ru.bothub.fire.data.model

/**
 * Котировка. Ключ [key] — это идентификатор инструмента в формате сайта
 * «РЫНОК:ИНСТРУМЕНТ» (например `CRYPTO:BTC`, `US:AAPL`, `VIZ:GOLD`, `IDX:IMOEX`).
 */
data class Quote(
    val key: String,
    val price: Double,
    val changePct: Double?,
    val direction: Int,          // -1 падение, 0 без изменений, +1 рост
    val currency: String?,
    val updatedAt: Long          // epoch millis
) {
    val market: String get() = key.substringBefore(':')
    val symbol: String get() = key.substringAfter(':')

    val isUp: Boolean get() = direction > 0
    val isDown: Boolean get() = direction < 0
}

/** Свеча. [time] — epoch millis, приведённый к общему виду для всех таймфреймов. */
data class Candle(
    val time: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double
)

/** Ряд свечей вместе с признаком «есть ещё история». */
data class CandleSeries(
    val symbolKey: String,
    val timeframe: String,
    val candles: List<Candle>,
    val hasMore: Boolean
)

/** Описание инструмента: тикер, биржа, доступные таймфреймы, шаг цены. */
data class SymbolInfo(
    val ref: String,
    val symbol: String,
    val name: String,
    val label: String,
    val market: String,
    val query: String,           // готовые параметры запроса свечей, напр. "market=crypto&symbol=BTC"
    val timeframes: List<String>,
    val defaultTimeframe: String,
    val currency: String?,
    val tick: Double,
    val href: String?
) {
    /** Ключ котировок для этого инструмента: `CRYPTO:BTC`. */
    val quoteKey: String get() = if (market.isNotBlank()) "$market:$symbol" else symbol
}

/** Результат поиска инструмента. */
data class SearchHit(
    val type: String,            // US, RU, CRYPTO, VIZ, page
    val symbol: String,
    val name: String,
    val typeLabel: String,
    val href: String?
)

/** Новость из ленты (важность 2..5). */
data class NewsStory(
    val id: Long,
    val title: String,
    val summary: String,
    val importance: Int,
    val topic: String,
    val region: String,
    val tickers: List<String>,
    val url: String?,
    val firstAt: Long
)

/** Условие ценового оповещения. */
enum class AlertCondition { ABOVE, BELOW, CHANGE_UP, CHANGE_DOWN }

/**
 * Пользовательское оповещение: «BTC выше 120 000» и подобные.
 * [lastTriggeredAt] нужен, чтобы одно и то же условие не срабатывало каждый тик.
 */
data class PriceAlert(
    val id: String,
    val symbolKey: String,
    val symbolName: String,
    val condition: AlertCondition,
    val targetPrice: Double,
    val changePct: Double?,
    val enabled: Boolean,
    val repeat: Boolean,
    val note: String?,
    val createdAt: Long,
    val lastTriggeredAt: Long?
)

/** Инструмент в списке наблюдения. */
data class WatchlistItem(
    val symbolKey: String,
    val symbolName: String,
    val addedAt: Long
)
