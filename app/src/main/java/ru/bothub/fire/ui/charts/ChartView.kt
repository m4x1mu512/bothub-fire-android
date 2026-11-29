package ru.bothub.fire.ui.charts

import android.content.Context
import android.graphics.Canvas
import android.graphics.PointF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import ru.bothub.fire.data.model.Candle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Виджет-график свечей.
 *
 * Вся отрисовка делегирована [ChartRenderer], поэтому виджет и PDF-отчёт
 * показывают один и тот же график.
 */
class ChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val renderer = ChartRenderer(emptyList(), null, false)

    /** Слушатель тапа по свече; получает null, если тап попал мимо свечей. */
    private var tapListener: ((Candle?) -> Unit)? = null

    /** Режим перекрестия: при касании по графику показывается точка с ценой и временем. */
    private var crosshairVisible = false

    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var tappedCandle: Candle? = null

    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop

    /** Плотность экрана: сколько пикселей в одном dp. */
    private val density: Float = resources.displayMetrics.density

    init {
        renderer.density = density
        isClickable = true
    }

    /**
     * Задаёт свечи и, опционально, текущую цену в реальном времени.
     */
    fun setData(candles: List<Candle>, livePrice: Double? = null) {
        renderer.candles = candles
        renderer.livePrice = livePrice
        invalidate()
    }

    /** Переключает тёмную/светлую палитру графика. */
    fun setDark(dark: Boolean) {
        renderer.isDark = dark
        invalidate()
    }

    /** Подписка на тап по свече. */
    fun setOnChartTapListener(listener: ((Candle?) -> Unit)?) {
        tapListener = listener
    }

    /**
     * Включает/выключает режим перекрестия.
     * В этом режиме касание и перетаскивание показывают перекрестие с ценой и временем.
     */
    fun setCrosshairVisible(visible: Boolean) {
        crosshairVisible = visible
        if (!visible) {
            renderer.crosshair = null
        }
        invalidate()
    }

    /** Признак режима перекрестия. */
    val isCrosshairVisible: Boolean get() = crosshairVisible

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

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                moved = false
                parent?.requestDisallowInterceptTouchEvent(true)
                if (crosshairVisible) updateCrosshair(event.x, event.y)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!moved && (abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop)) {
                    moved = true
                }
                if (crosshairVisible) updateCrosshair(event.x, event.y)
                return true
            }

            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!moved) {
                    tappedCandle = renderer.candleAtX(event.x, width)
                    performClick()
                }
                if (crosshairVisible) {
                    renderer.crosshair = null
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                renderer.crosshair = null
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
    }

    private companion object {
        /** Отношение высоты графика к ширине. */
        const val HEIGHT_RATIO = 0.62f

        /** Минимальная высота графика, dp. */
        const val MIN_HEIGHT_DP = 220f

        /** Ширина по умолчанию, если размер не задан ограничением. */
        const val DEFAULT_WIDTH_DP = 320f
    }
}
