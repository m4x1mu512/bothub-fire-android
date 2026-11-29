package ru.bothub.fire.data.repo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.bothub.fire.data.db.AppDatabase
import ru.bothub.fire.data.db.CandleEntity
import ru.bothub.fire.data.db.QuoteEntity
import ru.bothub.fire.data.db.WatchlistEntity
import ru.bothub.fire.data.model.Candle
import ru.bothub.fire.data.model.CandleSeries
import ru.bothub.fire.data.model.Quote
import ru.bothub.fire.data.model.SearchHit
import ru.bothub.fire.data.model.SymbolInfo
import ru.bothub.fire.data.model.WatchlistItem
import ru.bothub.fire.data.net.RestClient

/**
 * Доступ к рыночным данным: сеть + локальный кэш в Room.
 *
 * Кэш нужен не только для офлайна — по нему работают оповещения, когда сети нет,
 * а также восстанавливается список наблюдения при перезапуске приложения.
 */
class MarketRepository(
    private val rest: RestClient,
    private val db: AppDatabase
) {
    // ---- котировки ---------------------------------------------------------------

    /** Последние известные котировки из кэша — работает без сети. */
    suspend fun cachedQuotes(keys: List<String>): List<Quote> = withContext(Dispatchers.IO) {
        db.quoteDao().byKeys(keys).map { it.toModel() }
    }

    /** Обновляет котировки по сети и кладёт их в кэш. */
    suspend fun refreshQuotes(keys: List<String>): List<Quote> = withContext(Dispatchers.IO) {
        if (keys.isEmpty()) return@withContext emptyList()
        val quotes = rest.quotes(keys)
        db.quoteDao().upsert(quotes.map { it.toEntity() })
        quotes
    }

    /** Котировки из сети, а при её отсутствии — из кэша. */
    suspend fun quotes(keys: List<String>): List<Quote> = withContext(Dispatchers.IO) {
        val fresh = runCatching { refreshQuotes(keys) }.getOrDefault(emptyList())
        if (fresh.isNotEmpty()) fresh else cachedQuotes(keys)
    }

    // ---- инструменты и свечи ------------------------------------------------------

    /**
     * Описание инструмента. Ключ приходит в разных форматах: `CRYPTO:BTC`,
     * `US:AAPL` или слаг графика (`gold`). Если формат не подошёл, пробуем
     * варианты по очереди — так покрываются и «Визуализации» с локализованным
     * названием, и обычные тикеры.
     */
    suspend fun symbol(ref: String): SymbolInfo {
        val candidates = LinkedHashSet<String>()
        candidates += ref
        ref.substringAfter(':', missingDelimiterValue = "")
            .takeIf { it.isNotBlank() && it != ref }
            ?.let { candidates += it }
        if (!ref.contains(':')) candidates += "VIZ:$ref"
        var lastError: Throwable? = null
        candidates.forEach { candidate ->
            try {
                return rest.symbol(candidate)
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Инструмент не найден: $ref")
    }

    /**
     * Свечи по инструменту. Сначала отдаём кэш (мгновенно), затем обновляем из сети.
     */
    suspend fun candles(info: SymbolInfo, timeframe: String, limit: Int = 400): CandleSeries =
        withContext(Dispatchers.IO) {
            val cached = db.candleDao().series(info.quoteKey, timeframe).map { it.toModel() }
            val fresh = runCatching { rest.candles(info, timeframe, limit) }.getOrNull()
            if (fresh != null && fresh.candles.isNotEmpty()) {
                db.candleDao().upsert(fresh.candles.map { it.toEntity(info.quoteKey, timeframe) })
                fresh
            } else {
                CandleSeries(info.quoteKey, timeframe, cached, hasMore = false)
            }
        }

    /** Поиск инструментов; новости и страницы сайта отбрасываются. */
    suspend fun search(query: String): List<SearchHit> = withContext(Dispatchers.IO) {
        runCatching { rest.search(query) }
            .getOrDefault(emptyList())
            .filter { it.type.isNotBlank() && it.type.lowercase() !in NON_INSTRUMENT_TYPES }
    }

    // ---- список наблюдения --------------------------------------------------------

    suspend fun watchlist(): List<WatchlistItem> = withContext(Dispatchers.IO) {
        db.watchlistDao().all().map { WatchlistItem(it.symbolKey, it.symbolName, it.addedAt) }
    }

    suspend fun addToWatchlist(symbolKey: String, symbolName: String) = withContext(Dispatchers.IO) {
        db.watchlistDao().upsert(WatchlistEntity(symbolKey, symbolName, System.currentTimeMillis()))
    }

    suspend fun removeFromWatchlist(symbolKey: String) = withContext(Dispatchers.IO) {
        db.watchlistDao().delete(symbolKey)
    }
}

/** Типы результатов поиска, которые не являются биржевыми инструментами. */
private val NON_INSTRUMENT_TYPES = setOf("news", "page", "wiki", "forum", "blog")

internal fun Quote.toEntity() = QuoteEntity(
    key = key, price = price, changePct = changePct, direction = direction,
    currency = currency, updatedAt = updatedAt
)

internal fun QuoteEntity.toModel() = Quote(
    key = key, price = price, changePct = changePct, direction = direction,
    currency = currency, updatedAt = updatedAt
)

internal fun Candle.toEntity(symbolKey: String, timeframe: String) = CandleEntity(
    symbolKey = symbolKey, timeframe = timeframe, time = time,
    open = open, high = high, low = low, close = close, volume = volume
)

internal fun CandleEntity.toModel() = Candle(time, open, high, low, close, volume)
