package ru.bothub.fire.ui.charts

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import ru.bothub.fire.data.model.Candle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Отрисовщик графика в духе TradingView.
 *
 * Класс намеренно не наследует [android.view.View]: он рисует на произвольный
 * [Canvas], поэтому один и тот же код работает и на экране (см. ChartView),
 * и в PDF-отчёте (см. PdfExporter). В PDF все новые возможности выключены
 * по умолчанию, поэтому отчёт выглядит как раньше.
 *
 * Что умеет экранный вариант:
 *  - три типа графика: свечи, линия, область ([chartType]);
 *  - видимое окно свечей ([windowStart] / [windowCount]): цена
 *    автомасштабируется только по видимому диапазону, как в TradingView;
 *  - подпанель объёма ([showVolume]) и скользящие средние MA20/MA50
 *    ([showMovingAverages], см. [Indicators]);
 *  - фон-холст в фирменных цветах TradingView: тёмная тема `#131722`,
 *    рост `#089981`, падение `#F23645`.
 */
class ChartRenderer(
    /** Свечи для отрисовки, в хронологическом порядке. */
    var candles: List<Candle>,
    /** Текущая цена в реальном времени — рисуется пунктирной линией. */
    var livePrice: Double? = null,
    /** Тёмная тема оформления. */
    var isDark: Boolean = false
) {

    /** Масштаб: сколько пикселей в одном dp. В PDF-отчёте ставится 1 (1 pt ≈ 1 dp). */
    var density: Float = 1f

    /** Точка перекрестия в координатах холста; null — перекрестие не рисуется. */
    var crosshair: PointF? = null

    /** Тип графика: [CHART_CANDLES], [CHART_LINE] или [CHART_AREA]. */
    var chartType: Int = CHART_CANDLES

    /** Рисовать ли MA20 (синяя) и MA50 (оранжевая). */
    var showMovingAverages: Boolean = false

    /** Рисовать ли подпанель объёма под графиком цены. */
    var showVolume: Boolean = false

    /** Индекс первой видимой свечи в [candles]. */
    var windowStart: Int = 0

    /** Сколько свечей показать. [Int.MAX_VALUE] — все (поведение для PDF). */
    var windowCount: Int = Int.MAX_VALUE

    // ---- палитра в стиле TradingView (ARGB) ----------------------------------------

    private val lightBg = 0xFFFFFFFF.toInt()
    private val darkBg = 0xFF131722.toInt()
    private val lightGrid = 0x14131722
    private val darkGrid = 0x1FFFFFFF
    private val lightAxisText = 0x99131722.toInt()
    private val darkAxisText = 0x99D1D4DC.toInt()
    private val upColorValue = 0xFF089981.toInt()    // TradingView green
    private val downColorValue = 0xFFF23645.toInt()  // TradingView red
    private val neutralColorValue = 0xFF787B86.toInt()
    private val crosshairColorValue = 0xFF758696.toInt()
    private val maFastColor = 0xFF2962FF.toInt()
    private val maSlowColor = 0xFFFF6D00.toInt()

    private val bgColor: Int get() = if (isDark) darkBg else lightBg
    private val gridColor: Int get() = if (isDark) darkGrid else lightGrid
    private val axisTextColor: Int get() = if (isDark) darkAxisText else lightAxisText
    private val upColor: Int get() = upColorValue
    private val downColor: Int get() = downColorValue
    private val neutralColor: Int get() = neutralColorValue
    private val crosshairColor: Int get() = crosshairColorValue
    private val lineChartColor: Int
        get() = if (isDark) 0xFF6FA8FF.toInt() else 0xFF2962FF.toInt()

    // ---- кисти ---------------------------------------------------------------------

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val wickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val path = Path()
    private val tagRect = RectF()

    /** Формат подписи времени под графиком (UTC). */
    private val timeFormat = SimpleDateFormat("dd.MM HH:mm", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    // ---- геометрия -----------------------------------------------------------------

    private val axisWidthDp = 58f
    private val timeAxisHeightDp = 16f
    private val leftPadDp = 4f
    private val topPadDp = 6f
    private val textSizeDp = 10f
    private val gridLines = 4

    /** Доля высоты области графика, которую занимает подпанель объёма. */
    private val volumeFraction = 0.16f

    private class Layout(
        val left: Float,
        val top: Float,
        val right: Float,
        /** Верх временной оси (низ области объёма или цены). */
        val bottom: Float,
        /** Низ ценовой области — над объёмом, если он включён. */
        val priceBottom: Float,
        val volumeTop: Float,
        val volumeBottom: Float,
        val minPrice: Double,
        val maxPrice: Double,
        val count: Int,
        val canvasWidth: Int,
        val canvasHeight: Int
    ) {
        val width: Float get() = right - left
        val height: Float get() = priceBottom - top
        val slot: Float get() = if (count > 0) width / count else width

        fun y(price: Double): Float {
            val span = maxPrice - minPrice
            if (span <= 0.0) return top + height / 2f
            val t = ((price - minPrice) / span).toFloat()
            return priceBottom - t * height
        }

        fun price(y: Float): Double {
            val span = maxPrice - minPrice
            if (span <= 0.0 || height <= 0f) return minPrice
            return minPrice + ((priceBottom - y) / height).toDouble() * span
        }
    }

    private class Range(val lo: Double, val hi: Double) {
        val span: Double get() = hi - lo
    }

    /** Пара (первая видимая свеча, сколько свечей видно) с нормализацией к размеру ряда. */
    private fun resolvedWindow(total: Int): Pair<Int, Int> {
        if (total <= 0) return 0 to 0
        val start = windowStart.coerceIn(0, total - 1)
        val count = min(windowCount.coerceAtLeast(1), total - start)
        return start to count.coerceAtLeast(1)
    }

    /** Видимое окно свечей. При окне «все свечи» возвращает исходный список без копии. */
    private fun visibleCandles(): List<Candle> {
        val total = candles.size
        if (total == 0) return emptyList()
        val (start, count) = resolvedWindow(total)
        if (start == 0 && count >= total) return candles
        return candles.subList(start, start + count)
    }

    private fun isLastWindow(): Boolean {
        val total = candles.size
        if (total == 0) return false
        val (start, count) = resolvedWindow(total)
        return start + count >= total
    }

    private fun volumeHeight(height: Int): Float {
        if (!showVolume) return 0f
        val plotHeight = height - timeAxisHeightDp * density - topPadDp * density
        return max(0f, plotHeight * volumeFraction)
    }

    // ---- публичный API --------------------------------------------------------------

    fun draw(canvas: Canvas, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        bgPaint.color = bgColor
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val visible = visibleCandles()
        if (visible.isEmpty()) return

        val layout = layout(width, height, visible)
        if (layout.width <= 0f || layout.height <= 0f) return

        drawGrid(canvas, layout)
        when (chartType) {
            CHART_LINE -> drawCloseLine(canvas, layout, visible)
            CHART_AREA -> {
                drawArea(canvas, layout, visible)
                drawCloseLine(canvas, layout, visible)
            }
            else -> drawCandles(canvas, layout, visible)
        }
        if (showVolume) drawVolume(canvas, layout, visible)
        if (showMovingAverages) drawMovingAverages(canvas, layout, visible)
        drawLivePrice(canvas, layout)
        drawLastPrice(canvas, layout, visible)
        drawTimeAxis(canvas, layout, visible)
        drawCrosshair(canvas, layout, visible)
    }

    /** Свеча под горизонтальной координатой [x] в видимом окне (или null вне области). */
    fun candleAtX(x: Float, width: Int): Candle? {
        val visible = visibleCandles()
        if (visible.isEmpty() || width <= 0) return null
        val left = leftPadDp * density
        val right = width - axisWidthDp * density
        val slot = (right - left) / visible.size
        if (slot <= 0f) return null
        val index = ((x - left) / slot).toInt()
        if (index < 0 || index >= visible.size) return null
        return visible[index]
    }

    /** Цена по вертикальной координате [y] (или null, если данных нет). */
    fun priceAtY(y: Float, height: Int): Double? {
        val visible = visibleCandles()
        if (visible.isEmpty() || height <= 0) return null
        val range = priceRange(visible, isLastWindow())
        val top = topPadDp * density
        val priceBottom = height - timeAxisHeightDp * density - volumeHeight(height)
        val plotHeight = priceBottom - top
        if (plotHeight <= 0f || range.span <= 0.0) return range.lo
        return range.lo + ((priceBottom - y) / plotHeight).toDouble() * range.span
    }

    // ---- построение -----------------------------------------------------------------

    private fun layout(width: Int, height: Int, visible: List<Candle>): Layout {
        val range = priceRange(visible, isLastWindow())
        val bottomAll = height - timeAxisHeightDp * density
        val priceBottom = bottomAll - volumeHeight(height)
        return Layout(
            left = leftPadDp * density,
            top = topPadDp * density,
            right = width - axisWidthDp * density,
            bottom = bottomAll,
            priceBottom = priceBottom,
            volumeTop = if (showVolume) priceBottom + dp(4f) else priceBottom,
            volumeBottom = bottomAll,
            minPrice = range.lo,
            maxPrice = range.hi,
            count = visible.size,
            canvasWidth = width,
            canvasHeight = height
        )
    }

    /** Минимум и максимум по видимому окну, с запасом 5%. Живую цену учитываем только у правого края. */
    private fun priceRange(list: List<Candle>, includeLive: Boolean): Range {
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        for (candle in list) {
            if (candle.low < lo) lo = candle.low
            if (candle.high > hi) hi = candle.high
            if (candle.open < lo) lo = candle.open
            if (candle.open > hi) hi = candle.open
            if (candle.close < lo) lo = candle.close
            if (candle.close > hi) hi = candle.close
        }
        if (includeLive) {
            val live = livePrice
            if (live != null) {
                if (live < lo) lo = live
                if (live > hi) hi = live
            }
        }
        if (lo > hi) {
            lo = 0.0
            hi = 1.0
        }
        val span = hi - lo
        val pad = if (span > 0.0) span * 0.05 else max(abs(hi) * 0.01, 0.01)
        return Range(lo - pad, hi + pad)
    }

    // ---- отрисовка ------------------------------------------------------------------

    private fun drawGrid(canvas: Canvas, layout: Layout) {
        gridPaint.color = gridColor
        gridPaint.strokeWidth = dp(1f)
        textPaint.color = axisTextColor
        textPaint.textSize = dp(textSizeDp)
        textPaint.textAlign = Paint.Align.LEFT

        for (i in 0 until gridLines) {
            val t = i.toFloat() / (gridLines - 1)
            val y = layout.priceBottom - t * layout.height
            canvas.drawLine(layout.left, y, layout.right, y, gridPaint)

            val price = layout.minPrice + t * (layout.maxPrice - layout.minPrice)
            val minBaseline = textPaint.textSize
            val maxBaseline = maxOf(layout.canvasHeight - 2f, minBaseline)
            val baseline = (y + textPaint.textSize / 3f).coerceIn(minBaseline, maxBaseline)
            canvas.drawText(formatPrice(price), layout.right + dp(4f), baseline, textPaint)
        }

        for (i in 0 until gridLines) {
            val t = i.toFloat() / (gridLines - 1)
            val x = layout.left + t * layout.width
            canvas.drawLine(x, layout.top, x, layout.priceBottom, gridPaint)
            if (showVolume) {
                canvas.drawLine(x, layout.volumeTop, x, layout.volumeBottom, gridPaint)
            }
        }
    }

    private fun drawCandles(canvas: Canvas, layout: Layout, list: List<Candle>) {
        val slot = layout.slot
        val bodyWidth = max(dp(1f), min(slot * 0.62f, dp(14f)))
        wickPaint.strokeWidth = max(dp(1f), min(slot * 0.12f, dp(2f)))

        for ((index, candle) in list.withIndex()) {
            val cx = layout.left + slot * (index + 0.5f)
            val color = candleColor(candle)
            wickPaint.color = color
            bodyPaint.color = color

            canvas.drawLine(cx, layout.y(candle.high), cx, layout.y(candle.low), wickPaint)

            val yOpen = layout.y(candle.open)
            val yClose = layout.y(candle.close)
            val top = min(yOpen, yClose)
            val bottom = max(yOpen, yClose)
            val left = cx - bodyWidth / 2f
            val right = cx + bodyWidth / 2f
            if (bottom - top < dp(1f)) {
                canvas.drawLine(left, top, right, top, bodyPaint)
            } else {
                canvas.drawRect(left, top, right, bottom, bodyPaint)
            }
        }
    }

    /** Линия по ценам закрытия — основа графиков «Линия» и «Область». */
    private fun drawCloseLine(canvas: Canvas, layout: Layout, list: List<Candle>) {
        if (list.size < 2) return
        path.reset()
        val slot = layout.slot
        for ((index, candle) in list.withIndex()) {
            val x = layout.left + slot * (index + 0.5f)
            val y = layout.y(candle.close)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        linePaint.color = lineChartColor
        linePaint.strokeWidth = dp(1.6f)
        linePaint.pathEffect = null
        canvas.drawPath(path, linePaint)
    }

    /** Полупрозрачная заливка под линией закрытия для типа «Область». */
    private fun drawArea(canvas: Canvas, layout: Layout, list: List<Candle>) {
        if (list.size < 2) return
        val slot = layout.slot
        path.reset()
        var firstX = 0f
        var lastX = 0f
        for ((index, candle) in list.withIndex()) {
            val x = layout.left + slot * (index + 0.5f)
            val y = layout.y(candle.close)
            if (index == 0) {
                path.moveTo(x, y)
                firstX = x
            } else {
                path.lineTo(x, y)
            }
            lastX = x
        }
        path.lineTo(lastX, layout.priceBottom)
        path.lineTo(firstX, layout.priceBottom)
        path.close()
        areaPaint.color = withAlpha(lineChartColor, 0.22f)
        canvas.drawPath(path, areaPaint)
    }

    /** Бары объёма под графиком цены, окрашенные по направлению свечи. */
    private fun drawVolume(canvas: Canvas, layout: Layout, list: List<Candle>) {
        val maxVolume = list.maxOfOrNull { it.volume } ?: 0.0
        if (maxVolume <= 0.0) return
        val paneHeight = layout.volumeBottom - layout.volumeTop
        if (paneHeight <= 0f) return
        val slot = layout.slot
        val barWidth = max(dp(1f), min(slot * 0.62f, dp(14f)))

        gridPaint.color = gridColor
        gridPaint.strokeWidth = dp(1f)
        canvas.drawLine(layout.left, layout.volumeBottom, layout.right, layout.volumeBottom, gridPaint)

        for ((index, candle) in list.withIndex()) {
            if (candle.volume <= 0.0) continue
            val cx = layout.left + slot * (index + 0.5f)
            val fraction = (candle.volume / maxVolume).toFloat().coerceIn(0f, 1f)
            val top = layout.volumeBottom - max(dp(1f), fraction * paneHeight)
            bodyPaint.color = withAlpha(candleColor(candle), 0.55f)
            canvas.drawRect(cx - barWidth / 2f, top, cx + barWidth / 2f, layout.volumeBottom, bodyPaint)
        }
    }

    /** Скользящие средние по всему ряду, но точки — только для видимого окна. */
    private fun drawMovingAverages(canvas: Canvas, layout: Layout, visible: List<Candle>) {
        if (candles.size < 2) return
        val closes = candles.map { it.close }
        drawMovingAverage(canvas, layout, visible, Indicators.movingAverage(closes, MA_FAST), maFastColor)
        drawMovingAverage(canvas, layout, visible, Indicators.movingAverage(closes, MA_SLOW), maSlowColor)
    }

    private fun drawMovingAverage(
        canvas: Canvas,
        layout: Layout,
        visible: List<Candle>,
        values: List<Double?>,
        color: Int
    ) {
        val start = resolvedWindow(candles.size).first
        path.reset()
        var started = false
        for (index in visible.indices) {
            val value = values.getOrNull(start + index)
            if (value == null) {
                started = false
                continue
            }
            val x = layout.left + layout.slot * (index + 0.5f)
            val y = layout.y(value)
            if (!started) {
                path.moveTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
            }
        }
        if (!started) return
        linePaint.color = color
        linePaint.strokeWidth = dp(1.2f)
        linePaint.pathEffect = null
        canvas.drawPath(path, linePaint)
    }

    /** Пунктирная линия текущей цены в реальном времени. */
    private fun drawLivePrice(canvas: Canvas, layout: Layout) {
        val live = livePrice ?: return
        if (!isLastWindow()) return
        val y = layout.y(live)
        if (y < layout.top || y > layout.priceBottom) return
        linePaint.color = crosshairColor
        linePaint.strokeWidth = dp(1.2f)
        linePaint.pathEffect = DashPathEffect(floatArrayOf(dp(6f), dp(4f)), 0f)
        canvas.drawLine(layout.left, y, layout.right, y, linePaint)
        linePaint.pathEffect = null
    }

    /** Линия и бирка с ценой последней видимой свечи (или живой ценой у правого края). */
    private fun drawLastPrice(canvas: Canvas, layout: Layout, list: List<Candle>) {
        val last = list.last()
        val atEnd = isLastWindow()
        val displayPrice = if (atEnd) (livePrice ?: last.close) else last.close
        val color = when {
            displayPrice > last.open -> upColor
            displayPrice < last.open -> downColor
            else -> neutralColor
        }
        val y = layout.y(displayPrice)

        linePaint.color = withAlpha(color, 0.55f)
        linePaint.strokeWidth = dp(1f)
        linePaint.pathEffect = null
        canvas.drawLine(layout.left, y, layout.right, y, linePaint)

        textPaint.textSize = dp(textSizeDp)
        textPaint.color = Color.WHITE
        textPaint.textAlign = Paint.Align.CENTER

        val tagHeight = dp(textSizeDp + 6f)
        val tagY = y.coerceIn(layout.top + tagHeight / 2f, layout.priceBottom - tagHeight / 2f)
        tagRect.set(layout.right, tagY - tagHeight / 2f, layout.right + axisWidthDp * density, tagY + tagHeight / 2f)
        tagPaint.color = color
        canvas.drawRoundRect(tagRect, dp(3f), dp(3f), tagPaint)
        canvas.drawText(formatPrice(displayPrice), tagRect.centerX(), tagRect.centerY() + textPaint.textSize / 3f, textPaint)
    }

    /** Подписи времени под графиком: первая, средняя и последняя видимая свеча. */
    private fun drawTimeAxis(canvas: Canvas, layout: Layout, list: List<Candle>) {
        textPaint.textSize = dp(textSizeDp - 1f)
        textPaint.color = axisTextColor
        val baseline = layout.bottom + dp(timeAxisHeightDp - 3f)

        val lastIndex = list.size - 1
        val indices = listOf(0, list.size / 2, lastIndex).distinct()
        for (index in indices) {
            val x = layout.left + layout.slot * (index + 0.5f)
            textPaint.textAlign = when (index) {
                0 -> Paint.Align.LEFT
                lastIndex -> Paint.Align.RIGHT
                else -> Paint.Align.CENTER
            }
            canvas.drawText(formatTime(list[index].time), x, baseline, textPaint)
        }
        textPaint.textAlign = Paint.Align.LEFT
    }

    /** Перекрестие: вертикальная и горизонтальная линии плюс подписи. */
    private fun drawCrosshair(canvas: Canvas, layout: Layout, list: List<Candle>) {
        val point = crosshair ?: return
        val x = point.x.coerceIn(layout.left, layout.right)
        val y = point.y.coerceIn(layout.top, layout.priceBottom)

        linePaint.color = crosshairColor
        linePaint.strokeWidth = dp(1f)
        linePaint.pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(3f)), 0f)
        canvas.drawLine(x, layout.top, x, layout.priceBottom, linePaint)
        canvas.drawLine(layout.left, y, layout.right, y, linePaint)
        linePaint.pathEffect = null

        textPaint.textSize = dp(textSizeDp - 1f)
        textPaint.color = Color.WHITE
        textPaint.textAlign = Paint.Align.CENTER
        val tagHeight = dp(textSizeDp + 4f)
        tagRect.set(layout.right, y - tagHeight / 2f, layout.right + axisWidthDp * density, y + tagHeight / 2f)
        tagPaint.color = crosshairColor
        canvas.drawRoundRect(tagRect, dp(3f), dp(3f), tagPaint)
        canvas.drawText(
            formatPrice(layout.price(y)),
            tagRect.centerX(),
            tagRect.centerY() + textPaint.textSize / 3f,
            textPaint
        )

        val candle = candleAtX(x, layout.canvasWidth)
        if (candle != null) {
            textPaint.color = crosshairColor
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(
                formatTime(candle.time),
                x.coerceIn(layout.left, layout.right),
                layout.bottom + dp(timeAxisHeightDp - 3f),
                textPaint
            )
        }
        textPaint.textAlign = Paint.Align.LEFT
    }

    // ---- вспомогательное ------------------------------------------------------------

    private fun candleColor(candle: Candle): Int = when {
        candle.close > candle.open -> upColor
        candle.close < candle.open -> downColor
        else -> neutralColor
    }

    /** Цена без разделителя разрядов и с запятой в качестве десятичного знака. */
    private fun formatPrice(value: Double): String {
        val absolute = abs(value)
        val decimals = when {
            absolute >= 1000.0 -> 2
            absolute >= 1.0 -> 4
            absolute >= 0.01 -> 6
            else -> 8
        }
        val text = String.format(Locale.US, "%.${decimals}f", value)
        return if (text.contains('.')) text.trimEnd('0').trimEnd('.') else text
    }

    private fun formatTime(millis: Long): String = timeFormat.format(Date(millis))

    private fun dp(value: Float): Float = value * density

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = ((alpha.coerceIn(0f, 1f) * 255f).toInt() and 0xFF) shl 24
        return (a or (color and 0x00FFFFFF))
    }

    companion object {
        const val CHART_CANDLES = 0
        const val CHART_LINE = 1
        const val CHART_AREA = 2

        const val MA_FAST = 20
        const val MA_SLOW = 50
    }
}
