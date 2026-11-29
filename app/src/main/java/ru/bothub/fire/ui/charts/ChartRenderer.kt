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
 * Отрисовщик японских свечей.
 *
 * Класс намеренно не наследует [android.view.View]: он рисует на произвольный
 * [Canvas], поэтому один и тот же код работает и на экране (см. ChartView),
 * и в PDF-отчёте (см. PdfExporter).
 *
 * Фон не заливается — его рисует вызывающий код.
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

    // ---- палитра (ARGB) ------------------------------------------------------------

    // Светлая тема
    private val lightGrid = 0x14000000          // чёрный 8%
    private val lightAxisText = 0x8A1A1F2B.toInt()
    private val lightUp = 0xFF1FA85B.toInt()
    private val lightDown = 0xFFD93A3A.toInt()
    private val lightNeutral = 0xFF8A94A6.toInt()
    private val lightCloseLine = 0x551A1F2B
    private val lightCrosshair = 0x992F6FED.toInt()

    // Тёмная тема
    private val darkGrid = 0x1FFFFFFF            // белый 12%
    private val darkAxisText = 0x99ECEFF3.toInt()
    private val darkUp = 0xFF2ECC71.toInt()
    private val darkDown = 0xFFFF4D5E.toInt()
    private val darkNeutral = 0xFF8A94A6.toInt()
    private val darkCloseLine = 0x66ECEFF3
    private val darkCrosshair = 0x996FA8FF.toInt()

    private val gridColor: Int get() = if (isDark) darkGrid else lightGrid
    private val axisTextColor: Int get() = if (isDark) darkAxisText else lightAxisText
    private val upColor: Int get() = if (isDark) darkUp else lightUp
    private val downColor: Int get() = if (isDark) darkDown else lightDown
    private val neutralColor: Int get() = if (isDark) darkNeutral else lightNeutral
    private val closeLineColor: Int get() = if (isDark) darkCloseLine else lightCloseLine
    private val crosshairColor: Int get() = if (isDark) darkCrosshair else lightCrosshair

    // ---- кисти ---------------------------------------------------------------------

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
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

    /** Ширина колонки с ценой справа, dp. */
    private val axisWidthDp = 58f

    /** Высота строки подписи времени снизу, dp. */
    private val timeAxisHeightDp = 16f

    /** Отступы слева и сверху, dp. */
    private val leftPadDp = 4f
    private val topPadDp = 6f

    /** Размер текста, dp. */
    private val textSizeDp = 10f

    /** Число горизонтальных и вертикальных линий сетки. */
    private val gridLines = 4

    /**
     * Раскладка графика: прямоугольник области построения и ценовая шкала.
     */
    private class Layout(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val minPrice: Double,
        val maxPrice: Double,
        val count: Int,
        val canvasWidth: Int,
        val canvasHeight: Int
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val slot: Float get() = if (count > 0) width / count else width

        /** Экранная координата Y для цены. */
        fun y(price: Double): Float {
            val span = maxPrice - minPrice
            if (span <= 0.0) return top + height / 2f
            val t = ((price - minPrice) / span).toFloat()
            return bottom - t * height
        }

        /** Цена по экранной координате Y. */
        fun price(y: Float): Double {
            val span = maxPrice - minPrice
            if (span <= 0.0 || height <= 0f) return minPrice
            return minPrice + ((bottom - y) / height).toDouble() * span
        }
    }

    /** Ценовой диапазон со свечей (с запасом 5% сверху и снизу). */
    private class Range(val lo: Double, val hi: Double) {
        val span: Double get() = hi - lo
    }

    // ---- публичный API --------------------------------------------------------------

    /**
     * Рисует график в прямоугольнике [0, 0]..[width, height] холста.
     * Если свечей нет — ничего не рисует и не падает.
     */
    fun draw(canvas: Canvas, width: Int, height: Int) {
        val list = candles
        if (list.isEmpty() || width <= 0 || height <= 0) return

        val layout = layout(width, height, list)
        // Слишком маленькая область — рисовать нечего, но падать не должны.
        if (layout.width <= 0f || layout.height <= 0f) return

        drawGrid(canvas, layout)
        drawCandles(canvas, layout, list)
        drawCloseLine(canvas, layout, list)
        drawLivePrice(canvas, layout)
        drawLastPrice(canvas, layout, list)
        drawTimeAxis(canvas, layout, list)
        drawCrosshair(canvas, layout, list)
    }

    /**
     * Свеча под горизонтальной координатой [x] (или null, если точка вне области).
     * Используется для обработки тапа по графику.
     */
    fun candleAtX(x: Float, width: Int): Candle? {
        val list = candles
        if (list.isEmpty() || width <= 0) return null
        val left = leftPadDp * density
        val right = width - axisWidthDp * density
        val slot = (right - left) / list.size
        if (slot <= 0f) return null
        val index = ((x - left) / slot).toInt()
        if (index < 0 || index >= list.size) return null
        return list[index]
    }

    /** Цена по вертикальной координате [y] (или null, если данных нет). */
    fun priceAtY(y: Float, height: Int): Double? {
        val list = candles
        if (list.isEmpty() || height <= 0) return null
        val range = priceRange(list)
        val top = topPadDp * density
        val bottom = height - timeAxisHeightDp * density
        val plotHeight = bottom - top
        if (plotHeight <= 0f || range.span <= 0.0) return range.lo
        return range.lo + ((bottom - y) / plotHeight).toDouble() * range.span
    }

    // ---- построение -----------------------------------------------------------------

    private fun layout(width: Int, height: Int, list: List<Candle>): Layout {
        val range = priceRange(list)
        return Layout(
            left = leftPadDp * density,
            top = topPadDp * density,
            right = width - axisWidthDp * density,
            bottom = height - timeAxisHeightDp * density,
            minPrice = range.lo,
            maxPrice = range.hi,
            count = list.size,
            canvasWidth = width,
            canvasHeight = height
        )
    }

    /** Минимум и максимум цены по свечам и «живой» цене, с запасом 5%. */
    private fun priceRange(list: List<Candle>): Range {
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
        val live = livePrice
        if (live != null) {
            if (live < lo) lo = live
            if (live > hi) hi = live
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

        // Горизонтальные линии сетки с подписями цены справа.
        // t = 0 — нижняя линия (минимальная цена), t = 1 — верхняя (максимальная).
        for (i in 0 until gridLines) {
            val t = i.toFloat() / (gridLines - 1)
            val y = layout.bottom - t * layout.height
            canvas.drawLine(layout.left, y, layout.right, y, gridPaint)

            val price = layout.minPrice + t * (layout.maxPrice - layout.minPrice)
            val minBaseline = textPaint.textSize
            val maxBaseline = maxOf(layout.canvasHeight - 2f, minBaseline)
            val baseline = (y + textPaint.textSize / 3f).coerceIn(minBaseline, maxBaseline)
            canvas.drawText(formatPrice(price), layout.right + dp(4f), baseline, textPaint)
        }

        // Вертикальные линии сетки.
        for (i in 0 until gridLines) {
            val t = i.toFloat() / (gridLines - 1)
            val x = layout.left + t * layout.width
            canvas.drawLine(x, layout.top, x, layout.bottom, gridPaint)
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
                // Плоская свеча («доджи») — рисуем горизонтальной чертой.
                canvas.drawLine(left, top, right, top, bodyPaint)
            } else {
                canvas.drawRect(left, top, right, bottom, bodyPaint)
            }
        }
    }

    /** Линия по ценам закрытия. */
    private fun drawCloseLine(canvas: Canvas, layout: Layout, list: List<Candle>) {
        if (list.size < 2) return
        path.reset()
        val slot = layout.slot
        for ((index, candle) in list.withIndex()) {
            val x = layout.left + slot * (index + 0.5f)
            val y = layout.y(candle.close)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        linePaint.color = closeLineColor
        linePaint.strokeWidth = dp(1.2f)
        linePaint.pathEffect = null
        canvas.drawPath(path, linePaint)
    }

    /** Пунктирная линия текущей цены в реальном времени. */
    private fun drawLivePrice(canvas: Canvas, layout: Layout) {
        val live = livePrice ?: return
        val y = layout.y(live)
        if (y < layout.top || y > layout.bottom) return
        linePaint.color = crosshairColor
        linePaint.strokeWidth = dp(1.2f)
        linePaint.pathEffect = DashPathEffect(floatArrayOf(dp(6f), dp(4f)), 0f)
        canvas.drawLine(layout.left, y, layout.right, y, linePaint)
        linePaint.pathEffect = null
    }

    /** Линия и бирка с ценой последней свечи. */
    private fun drawLastPrice(canvas: Canvas, layout: Layout, list: List<Candle>) {
        val last = list.last()
        val color = candleColor(last)
        val y = layout.y(last.close)

        linePaint.color = withAlpha(color, 0.55f)
        linePaint.strokeWidth = dp(1f)
        linePaint.pathEffect = null
        canvas.drawLine(layout.left, y, layout.right, y, linePaint)

        textPaint.textSize = dp(textSizeDp)
        textPaint.color = Color.WHITE
        textPaint.textAlign = Paint.Align.CENTER

        val tagHeight = dp(textSizeDp + 6f)
        tagRect.set(layout.right, y - tagHeight / 2f, layout.right + axisWidthDp * density, y + tagHeight / 2f)
        tagPaint.color = color
        canvas.drawRoundRect(tagRect, dp(3f), dp(3f), tagPaint)
        canvas.drawText(formatPrice(last.close), tagRect.centerX(), tagRect.centerY() + textPaint.textSize / 3f, textPaint)
    }

    /** Подписи времени под графиком: первая, средняя и последняя свеча. */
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
        val y = point.y.coerceIn(layout.top, layout.bottom)

        linePaint.color = crosshairColor
        linePaint.strokeWidth = dp(1f)
        linePaint.pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(3f)), 0f)
        canvas.drawLine(x, layout.top, x, layout.bottom, linePaint)
        canvas.drawLine(layout.left, y, layout.right, y, linePaint)
        linePaint.pathEffect = null

        // Подпись цены на правой оси.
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

        // Подпись времени выбранной свечи под графиком.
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

    /** Прозрачность цвета: [alpha] — доля от 0 до 1. */
    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = ((alpha.coerceIn(0f, 1f) * 255f).toInt() and 0xFF) shl 24
        return (a or (color and 0x00FFFFFF))
    }
}
