package ru.bothub.fire.ui.charts

import android.content.Context
import android.graphics.Canvas
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import ru.bothub.fire.data.model.Candle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Виджет-график в духе TradingView.
 *
 * Вся отрисовка делегирована [ChartRenderer], поэтому виджет и PDF-отчёт
 * показывают один и тот же график.
 *
 * Жесты (как в мобильном TradingView):
 *  - свайп — панорама по истории;
 *  - щипок — масштаб (сколько свечей видно), цена автомасштабируется;
 *  - долгое нажатие и движение — перекрестие, слушатель получает свечу
 *    под пальцем (для OHLC-легенды над графиком);
 *  - двойной тап — сброс к последним [DEFAULT_VISIBLE] свечам.
 *
 * Раньше график всегда показывал все 400 свечей, сжатые в ширину экрана:
 * свечи превращались в тонкие полоски, пользоваться этим было неудобно.
 */
class ChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val renderer = ChartRenderer(emptyList(), null, false)

    /** Слушатель выбора свечи (тап или перекрестие); null — тап мимо свечей. */
    private var tapListener: ((Candle?) -> Unit)? = null

    /** Внешний режим перекрестия: каждый жест сразу двигает перекрестие, без панорамы. */
    private var crosshairVisible = false

    /** Перекрестие активно после долгого нажатия (current gesture). */
    private var crosshairMode = false

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var moved = false
    private var scaling = false
    private var panAccum = 0f
    private var tappedCandle: Candle? = null

    private var windowStart: Int = 0
    private var windowCount: Int = DEFAULT_VISIBLE

    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private val density: Float = resources.displayMetrics.density

    private val handler = Handler(Looper.getMainLooper())
    private val longPressRunnable = Runnable {
        crosshairMode = true
        updateCrosshair(downX, downY)
    }

    // У ScaleGestureDetector нет SimpleOnGestureListener (в отличие от GestureDetector):
    // реализуем интерфейс OnScaleGestureListener напрямую, все три метода.
    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.OnScaleGestureListener {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                scaling = true
                handler.removeCallbacks(longPressRunnable)
                crosshairMode = false
                renderer.crosshair = null
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomBy(detector.scaleFactor, detector.focusX)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                scaling = false
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(event: MotionEvent): Boolean {
                resetWindow()
                return true
            }
        }
    )

    init {
        renderer.density = density
        isClickable = true
    }

    /**
     * Задаёт свечи и, опционально, текущую цену в реальном времени.
     *
     * Окно панорамы/зума сохраняется, кроме одного случая: если окно было
     * прижато к правому краю (пользователь смотрит последние свечи), а
     * ряд вырос за счёт ролловера/REST-сверки, окно сдвигается следом,
     * чтобы новая свеча и живая цена не выпали из видимой области.
     */
    fun setData(candles: List<Candle>, livePrice: Double? = null) {
        val oldTotal = renderer.candles.size
        val stickToEnd = oldTotal > 0 && windowStart + windowCount >= oldTotal
        renderer.candles = candles
        renderer.livePrice = livePrice
        if (stickToEnd && candles.isNotEmpty()) {
            windowCount = windowCount.coerceIn(min(MIN_VISIBLE, candles.size), candles.size)
            windowStart = candles.size - windowCount
        }
        syncWindow()
    }

    /** Переключает тёмную/светлую палитру графика. */
    fun setDark(dark: Boolean) {
        renderer.isDark = dark
        invalidate()
    }

    /** Тип графика: [ChartRenderer.CHART_CANDLES] / [ChartRenderer.CHART_LINE] / [ChartRenderer.CHART_AREA]. */
    fun setChartType(type: Int) {
        renderer.chartType = type
        invalidate()
    }

    /** Включает/выключает скользящие средние MA20 и MA50. */
    fun setShowMovingAverages(show: Boolean) {
        renderer.showMovingAverages = show
        invalidate()
    }

    /** Включает/выключает подпанель объёма. */
    fun setShowVolume(show: Boolean) {
        renderer.showVolume = show
        invalidate()
    }

    /** Сброс окна к последним [DEFAULT_VISIBLE] свечам (вызывать после загрузки нового ряда). */
    fun resetWindow() {
        val total = renderer.candles.size
        if (total <= 0) {
            windowStart = 0
            windowCount = DEFAULT_VISIBLE
        } else {
            windowCount = min(DEFAULT_VISIBLE, total)
            windowStart = total - windowCount
        }
        renderer.crosshair = null
        syncWindow()
    }

    /** Сколько свечей сейчас видно. */
    fun visibleCandleCount(): Int = windowCount.coerceAtMost(renderer.candles.size)

    /** Подписка на выбор свечи тапом или перекрестием. */
    fun setOnChartTapListener(listener: ((Candle?) -> Unit)?) {
        tapListener = listener
    }

    /**
     * Включает/выключает «принудительное» перекрестие: касание сразу показывает
     * перекрестие вместо панорамы. Долгое нажатие работает и без этого флага.
     */
    fun setCrosshairVisible(visible: Boolean) {
        crosshairVisible = visible
        if (!visible) {
            renderer.crosshair = null
            crosshairMode = false
        }
        invalidate()
    }

    /** Признак принудительного режима перекрестия. */
    val isCrosshairVisible: Boolean get() = crosshairVisible

    private fun syncWindow() {
        val total = renderer.candles.size
        if (total <= 0) {
            windowStart = 0
            if (windowCount <= 0) windowCount = DEFAULT_VISIBLE
        } else {
            windowCount = windowCount.coerceIn(min(MIN_VISIBLE, total), total)
            windowStart = windowStart.coerceIn(0, (total - windowCount).coerceAtLeast(0))
        }
        renderer.windowStart = windowStart
        renderer.windowCount = windowCount
        invalidate()
    }

    private fun zoomBy(scaleFactor: Float, focusX: Float) {
        if (scaleFactor <= 0f || !scaleFactor.isFinite()) return
        val total = renderer.candles.size
        if (total <= 0 || width <= 0) return
        val fraction = if (width > 0) (focusX / width).coerceIn(0f, 1f) else 0.5f
        val anchor = windowStart + windowCount * fraction
        val newCount = (windowCount / scaleFactor).roundToInt()
            .coerceIn(min(MIN_VISIBLE, total), total)
        val newStart = (anchor - newCount * fraction).roundToInt()
            .coerceIn(0, (total - newCount).coerceAtLeast(0))
        windowCount = newCount
        windowStart = newStart
        syncWindow()
    }

    private fun panBy(deltaX: Float) {
        if (width <= 0 || windowCount <= 0) return
        val plotWidth = (width - AXIS_WIDTH_DP * density).coerceAtLeast(1f)
        val slot = plotWidth / windowCount
        if (slot <= 0f) return
        panAccum += -deltaX / slot
        val shift = panAccum.toInt()
        if (shift == 0) return
        val total = renderer.candles.size
        val maxStart = (total - windowCount).coerceAtLeast(0)
        val newStart = (windowStart + shift).coerceIn(0, maxStart)
        if (newStart != windowStart) {
            windowStart = newStart
            panAccum -= shift
            syncWindow()
        } else {
            panAccum = 0f
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val specWidth = MeasureSpec.getSize(widthMeasureSpec)
        val specHeight = MeasureSpec.getSize(heightMeasureSpec)

        val measuredWidth = when (widthMode) {
            MeasureSpec.EXACTLY, MeasureSpec.AT_MOST -> specWidth
            else -> (DEFAULT_WIDTH_DP * density).roundToInt()
        }
        val ratioHeight = (measuredWidth * HEIGHT_RATIO).roundToInt()
        val minHeight = (MIN_HEIGHT_DP * density).roundToInt()

        val measuredHeight = when (heightMode) {
            MeasureSpec.EXACTLY -> specHeight
            MeasureSpec.AT_MOST -> minOf(specHeight, max(ratioHeight, minHeight))
            else -> max(ratioHeight, minHeight)
        }
        setMeasuredDimension(measuredWidth, measuredHeight)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        renderer.draw(canvas, width, height)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(longPressRunnable)
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        if (scaling) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastX = event.x
                moved = false
                panAccum = 0f
                parent?.requestDisallowInterceptTouchEvent(true)
                handler.removeCallbacks(longPressRunnable)
                if (crosshairVisible) {
                    crosshairMode = true
                    updateCrosshair(event.x, event.y)
                } else {
                    crosshairMode = false
                    handler.postDelayed(
                        longPressRunnable,
                        ViewConfiguration.getLongPressTimeout().toLong()
                    )
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!moved && (abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop)) {
                    moved = true
                    handler.removeCallbacks(longPressRunnable)
                }
                if (crosshairMode || crosshairVisible) {
                    updateCrosshair(event.x, event.y)
                } else if (moved) {
                    panBy(event.x - lastX)
                }
                lastX = event.x
                return true
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                parent?.requestDisallowInterceptTouchEvent(false)
                if (crosshairMode || crosshairVisible) {
                    val candle = renderer.candleAtX(event.x, width)
                    if (candle != null) {
                        tappedCandle = candle
                        tapListener?.invoke(candle)
                    }
                    renderer.crosshair = null
                    crosshairMode = false
                    invalidate()
                } else if (!moved) {
                    tappedCandle = renderer.candleAtX(event.x, width)
                    performClick()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                parent?.requestDisallowInterceptTouchEvent(false)
                renderer.crosshair = null
                crosshairMode = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        tapListener?.invoke(tappedCandle)
        return true
    }

    private fun updateCrosshair(x: Float, y: Float) {
        renderer.crosshair = PointF(x, y)
        invalidate()
        val candle = renderer.candleAtX(x, width)
        if (candle != null) {
            tapListener?.invoke(candle)
        }
    }

    private companion object {
        const val HEIGHT_RATIO = 0.62f
        const val MIN_HEIGHT_DP = 220f
        const val DEFAULT_WIDTH_DP = 320f

        /** Сколько свечей видно после загрузки / сброса — как на мобильном TradingView. */
        const val DEFAULT_VISIBLE = 100

        /** Минимальный зум щипком. */
        const val MIN_VISIBLE = 20

        /** Ширина ценовой оси в рендерере — нужна, чтобы панорама считала ширину слота. */
        const val AXIS_WIDTH_DP = 58f
    }
}
