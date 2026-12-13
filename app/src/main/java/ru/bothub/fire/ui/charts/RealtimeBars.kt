package ru.bothub.fire.ui.charts

import ru.bothub.fire.data.model.Candle
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

/**
 * Формирование баров в реальном времени по ценовым тикам — как модель
 * TradingView: тик внутри текущего интервала обновляет последнюю свечу
 * (close/high/low), тик за границей интервала завершает её и открывает
 * новую. История при этом не перезапрашивается на каждом тике.
 *
 * Точность объёма этим не гарантируется: живой фид BotHub FiRe отдаёт
 * котировки-снимки, а не ленту сделок, поэтому объём/экстремумы между
 * снимками восстанавливаются последующей REST-сверкой хвоста ряда
 * (см. ChartsFragment.refreshLatestCandles).
 */
object RealtimeBars {

    data class TickResult(
        val candles: List<Candle>,
        /** Изменилась ли последняя свеча или была добавлена новая. */
        val changed: Boolean,
        /** Тик пересёк границу интервала и открыл новую свечу. */
        val rolledOver: Boolean,
        /** Свеча, которую обсчитал тик (текущий бар после обновления). */
        val currentBar: Candle?,
        /** Время бара, открытого до этого тика (для переноса OHLC-легенды). */
        val previousBarTime: Long?
    )

    /**
     * Применяет один ценовой тик к ряду свечей.
     *
     * @param timeframe код таймфрейма в формате сайта (`1min`, `5min`, `1h`, `1d`, `1w`, `1mo`).
     * @param tickTime серверное время тика, epoch millis; должно быть > 0.
     * @param price цена тика.
     * @param cumulativeVolume кумулятивный объём текущего бара, если источник его отдаёт.
     */
    fun applyTick(
        candles: List<Candle>,
        timeframe: String,
        tickTime: Long,
        price: Double,
        cumulativeVolume: Double? = null
    ): TickResult {
        val last = candles.lastOrNull()
            ?: return TickResult(candles, changed = false, rolledOver = false, currentBar = null, previousBarTime = null)
        if (tickTime <= 0L || !price.isFinite() || price <= 0.0) {
            return TickResult(candles, changed = false, rolledOver = false, currentBar = last, previousBarTime = last.time)
        }
        // Тик из уже закрытого интервала — устаревший снимок, бар не трогаем:
        // график всё равно покажет цену пунктирной живой линией.
        if (tickTime < last.time) {
            return TickResult(candles, changed = false, rolledOver = false, currentBar = last, previousBarTime = last.time)
        }

        val bucket = bucketStart(last, candles, timeframe, tickTime)
        if (bucket < last.time) {
            return TickResult(candles, changed = false, rolledOver = false, currentBar = last, previousBarTime = last.time)
        }
        if (bucket == last.time) {
            val volume = cumulativeVolume?.takeIf { it.isFinite() && it >= 0.0 } ?: last.volume
            val updated = last.copy(
                high = maxOf(last.high, last.open, price),
                low = minOf(last.low, last.open, price),
                close = price,
                volume = volume
            )
            if (updated == last) {
                return TickResult(candles, changed = false, rolledOver = false, currentBar = last, previousBarTime = last.time)
            }
            val next = candles.toMutableList().also { it[it.lastIndex] = updated }
            return TickResult(next, changed = true, rolledOver = false, currentBar = updated, previousBarTime = last.time)
        }

        // Новый интервал: прежний бар закрыт, открываем бар по первому
        // доступному тику нового интервала (open уточнит REST-сверка).
        val volume = cumulativeVolume?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val opened = Candle(time = bucket, open = price, high = price, low = price, close = price, volume = volume)
        return TickResult(
            candles = candles + opened,
            changed = true,
            rolledOver = true,
            currentBar = opened,
            previousBarTime = last.time
        )
    }

    /**
     * Слияние локального (уже слегка “подрисованного” тиками) ряда с
     * авторитетным серверным хвостом: серверные свечи перезаписывают
     * локальные по времени, локальная история сохраняется. Полный
     * серверный ряд (>= локального) принимается целиком.
     */
    fun mergeAuthoritative(local: List<Candle>, fresh: List<Candle>, maxCandles: Int = 400): List<Candle> {
        if (fresh.isEmpty()) return trim(local, maxCandles)
        val sortedFresh = fresh.sortedBy { it.time }
        if (sortedFresh.size >= local.size && local.isNotEmpty()) {
            return trim(sortedFresh, maxCandles)
        }
        val byTime = LinkedHashMap<Long, Candle>(local.size + sortedFresh.size)
        local.sortedBy { it.time }.forEach { byTime[it.time] = it }
        sortedFresh.forEach { byTime[it.time] = it }
        return trim(byTime.values.toList(), maxCandles)
    }

    /** Интервал REST-сверки хвоста: шестая часть таймфрейма, в пределах 10..60 секунд. */
    fun reconcileIntervalMs(timeframe: String): Long {
        val duration = durationMs(timeframe) ?: return 60_000L
        return (duration / 6).coerceIn(10_000L, 60_000L)
    }

    /** Длительность интервала в миллисекундах; null — у месячного и нестандартных кодов. */
    fun durationMs(timeframe: String): Long? {
        val sec = 1_000L
        val min = 60_000L
        val hour = 60L * min
        val day = 24L * hour
        return when (timeframe.trim().lowercase()) {
            "1min", "1m" -> min
            "5min", "5m" -> 5 * min
            "15min", "15m" -> 15 * min
            "30min", "30m" -> 30 * min
            "1h", "60min", "60m" -> hour
            "4h", "240min" -> 4 * hour
            "1d", "1day" -> day
            "1w", "1week" -> 7 * day
            "1s", "1sec" -> sec
            "5s", "5sec" -> 5 * sec
            "15s", "15sec" -> 15 * sec
            else -> null
        }
    }

    /**
     * Начало интервала, которому принадлежит тик. Считается от начала
     * последнего бара, а не от эпохи: так сохраняется фаза рынка
     * (например, дневной бар US-акций начинается не в полночь UTC).
     */
    private fun bucketStart(last: Candle, candles: List<Candle>, timeframe: String, tickTime: Long): Long {
        val tf = timeframe.trim().lowercase()
        if (tf == "1mo" || tf == "1month") {
            val nextStart = addMonths(monthStart(last.time), 1)
            if (tickTime < nextStart) return last.time
            val tickBucket = monthStart(tickTime)
            return if (tickBucket > last.time) tickBucket else nextStart
        }
        val step = durationMs(tf)
            ?: inferredStep(candles)
            ?: return last.time
        if (step <= 0L) return last.time
        val steps = (tickTime - last.time) / step
        return last.time + steps * step
    }

    private fun inferredStep(candles: List<Candle>): Long? {
        if (candles.size < 2) return null
        val step = candles.last().time - candles[candles.lastIndex - 1].time
        return step.takeIf { it > 0L }
    }

    private fun monthStart(millis: Long): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = millis
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun addMonths(millis: Long, months: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = millis
            add(Calendar.MONTH, months)
        }.timeInMillis

    private fun trim(candles: List<Candle>, maxCandles: Int): List<Candle> {
        if (maxCandles <= 0 || candles.size <= maxCandles) return candles
        // Последний дубль по времени оставляем один — самый свежий в исходном порядке.
        val newest = LinkedHashMap<Long, Candle>()
        candles.sortedBy { it.time }.forEach { newest[it.time] = it }
        val sorted = newest.values.toList()
        return if (sorted.size <= maxCandles) sorted else sorted.takeLast(maxCandles)
    }
}
