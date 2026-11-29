package ru.bothub.fire.export

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import ru.bothub.fire.data.model.Candle
import ru.bothub.fire.data.model.Quote
import ru.bothub.fire.ui.charts.ChartRenderer
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Ширина страницы A4, pt. */
private const val PAGE_WIDTH = 595

/** Высота страницы A4, pt. */
private const val PAGE_HEIGHT = 842

/** Поля страницы, pt. */
private const val MARGIN = 40f

/** Максимальное количество свечей в таблице отчёта. */
private const val MAX_TABLE_ROWS = 40

/** Максимальное количество котировок в таблице отчёта. */
private const val MAX_QUOTE_ROWS = 12

/** Высота строки таблицы, pt. */
private const val ROW_HEIGHT = 12.5f

/** Место под подвал страницы, pt. */
private const val FOOTER_SPACE = 28f

/** Высота графика в отчёте, pt. */
private const val CHART_HEIGHT = 230f

/**
 * Экспорт рыночных данных в PDF-отчёт.
 *
 * Отчёт собирается на белом фоне, страница A4 (595×842 pt), шрифты только
 * системные ([Typeface.DEFAULT] и [Typeface.DEFAULT_BOLD]), график рисуется
 * тем же [ChartRenderer], что и на экране.
 */
object PdfExporter {

    /**
     * Собирает PDF-отчёт и возвращает файл в каталоге экспорта
     * ([Context.getExternalFilesDir] с подкаталогом `exports`).
     */
    fun export(
        context: Context,
        fileName: String,
        title: String,
        subtitle: String?,
        candles: List<Candle>,
        quotes: List<Quote>
    ): File {
        val document = PdfDocument()
        try {
            val report = Report(document)
            report.drawTitle(title, subtitle)
            report.drawKeyFigures(candles)
            report.drawQuotes(quotes)
            report.drawChart(candles)
            report.drawCandleTable(candles)
            report.close()

            val file = File(CsvExporter.exportDir(context), CsvExporter.safeFileName(fileName))
            FileOutputStream(file).use { output -> document.writeTo(output) }
            return file
        } finally {
            document.close()
        }
    }

    /**
     * Вспомогательный класс отчёта: ведёт страницы, переносит содержимое
     * на новую страницу при нехватке места и рисует типовые блоки.
     */
    private class Report(private val document: PdfDocument) {

        private var page: PdfDocument.Page? = null
        private var canvas: Canvas? = null
        private var pageNumber = 0

        /** Текущая позиция по вертикали, pt. */
        var cursor = MARGIN
            private set

        private val backgroundPaint = Paint().apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = 20f
            color = Color.BLACK
        }
        private val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            textSize = 10.5f
            color = 0xFF5A6472.toInt()
        }
        private val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = 12.5f
            color = Color.BLACK
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            textSize = 8.5f
            color = 0xFF5A6472.toInt()
        }
        private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = 11f
            color = Color.BLACK
        }
        private val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            textSize = 8.5f
            color = 0xFF8A94A6.toInt()
        }
        private val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = 8.5f
            color = Color.BLACK
        }
        private val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            textSize = 8f
            color = Color.BLACK
        }
        private val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            textSize = 8f
            color = 0xFF8A94A6.toInt()
        }
        private val headerBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFFF1F3F7.toInt()
        }
        private val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.6f
            color = 0xFFD5D9E0.toInt()
        }
        private val rowRulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.4f
            color = 0xFFE8EBF0.toInt()
        }
        private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.6f
            color = 0xFFE2E6EC.toInt()
        }

        /** Титульный блок: заголовок, подзаголовок и линейка. */
        fun drawTitle(title: String, subtitle: String?) {
            newPage()
            val current = canvas ?: return
            current.drawText(title, MARGIN, cursor + titlePaint.textSize, titlePaint)
            cursor += titlePaint.textSize + 6f
            if (!subtitle.isNullOrBlank()) {
                current.drawText(subtitle, MARGIN, cursor + subtitlePaint.textSize, subtitlePaint)
                cursor += subtitlePaint.textSize + 4f
            }
            cursor += 6f
            current.drawLine(MARGIN, cursor, PAGE_WIDTH - MARGIN, cursor, rulePaint)
            cursor += 14f
        }

        /** Блок «Ключевые цифры»: открытие, максимум, минимум, закрытие, изменение, средняя. */
        fun drawKeyFigures(candles: List<Candle>) {
            if (candles.isEmpty()) return
            drawSection("Ключевые цифры")
            val current = canvas ?: return

            val first = candles.first()
            val last = candles.last()
            val change = if (first.open != 0.0) (last.close - first.open) / first.open * 100.0 else 0.0
            val average = candles.sumOf { it.close } / candles.size
            val figures = listOf(
                "Открытие" to formatNumber(first.open),
                "Максимум" to formatNumber(candles.maxOf { it.high }),
                "Минимум" to formatNumber(candles.minOf { it.low }),
                "Закрытие" to formatNumber(last.close),
                "Изменение" to formatPercent(change),
                "Средняя" to formatNumber(average)
            )

            val cellWidth = (PAGE_WIDTH - 2 * MARGIN) / 2f
            val rowHeight = 32f
            for ((index, figure) in figures.withIndex()) {
                val column = index % 2
                val row = index / 2
                val x = MARGIN + column * cellWidth + 8f
                val y = cursor + row * rowHeight
                current.drawText(figure.first, x, y + 10f, labelPaint)
                current.drawText(figure.second, x, y + 24f, valuePaint)
            }
            cursor += rowHeight * 3f + 10f
        }

        /** Таблица котировок. */
        fun drawQuotes(quotes: List<Quote>) {
            if (quotes.isEmpty()) return
            drawSection("Котировки")
            val rows = quotes.take(MAX_QUOTE_ROWS)
            if (quotes.size > rows.size) {
                drawNote("показаны первые ${rows.size} из ${quotes.size}")
            }
            val columns = listOf(
                "Ключ" to 150f,
                "Инструмент" to 130f,
                "Цена" to 120f,
                "Изменение" to 115f
            )
            drawTableHeader(columns)
            var headerNeeded = false
            for (quote in rows) {
                if (cursor + ROW_HEIGHT > PAGE_HEIGHT - MARGIN - FOOTER_SPACE) {
                    newPage()
                    headerNeeded = true
                }
                if (headerNeeded) {
                    drawTableHeader(columns)
                    headerNeeded = false
                }
                val current = canvas ?: return
                val values = listOf(
                    quote.key,
                    quote.symbol,
                    formatNumber(quote.price),
                    quote.changePct?.let { formatPercent(it) } ?: "—"
                )
                var x = MARGIN
                for ((index, column) in columns.withIndex()) {
                    if (index == 0) {
                        current.drawText(values[index], x, cursor + cellPaint.textSize, cellPaint)
                    } else {
                        cellPaint.textAlign = Paint.Align.RIGHT
                        current.drawText(values[index], x + column.second, cursor + cellPaint.textSize, cellPaint)
                        cellPaint.textAlign = Paint.Align.LEFT
                    }
                    x += column.second
                }
                cursor += ROW_HEIGHT
                current.drawLine(MARGIN, cursor - 2f, PAGE_WIDTH - MARGIN, cursor - 2f, rowRulePaint)
            }
            cursor += 6f
        }

        /** График свечей — рисуется тем же кодом, что и на экране. */
        fun drawChart(candles: List<Candle>) {
            if (candles.isEmpty()) return
            drawSection("График")
            ensureSpace(CHART_HEIGHT + 20f)
            val current = canvas ?: return

            val chartWidth = PAGE_WIDTH - 2 * MARGIN
            val top = cursor
            current.drawRect(MARGIN, top, MARGIN + chartWidth, top + CHART_HEIGHT, framePaint)

            val renderer = ChartRenderer(candles, null, false)
            renderer.density = 1f
            current.save()
            current.translate(MARGIN, top)
            renderer.draw(current, chartWidth.toInt(), CHART_HEIGHT.toInt())
            current.restore()

            cursor = top + CHART_HEIGHT + 16f
        }

        /** Таблица последних свечей (не больше [MAX_TABLE_ROWS]). */
        fun drawCandleTable(candles: List<Candle>) {
            if (candles.isEmpty()) return
            drawSection("Последние свечи")
            val rows = candles.takeLast(MAX_TABLE_ROWS)
            if (candles.size > rows.size) {
                drawNote("показаны последние ${rows.size} из ${candles.size}")
            }
            val columns = listOf(
                "Время" to 104f,
                "Открытие" to 82f,
                "Максимум" to 82f,
                "Минимум" to 82f,
                "Закрытие" to 82f,
                "Объём" to 83f
            )

            var headerNeeded = true
            for (candle in rows) {
                if (cursor + ROW_HEIGHT > PAGE_HEIGHT - MARGIN - FOOTER_SPACE) {
                    newPage()
                    headerNeeded = true
                }
                if (headerNeeded) {
                    drawTableHeader(columns)
                    headerNeeded = false
                }
                val current = canvas ?: return
                val values = listOf(
                    formatDateTime(candle.time),
                    formatNumber(candle.open),
                    formatNumber(candle.high),
                    formatNumber(candle.low),
                    formatNumber(candle.close),
                    formatNumber(candle.volume)
                )
                var x = MARGIN
                for ((index, column) in columns.withIndex()) {
                    if (index == 0) {
                        current.drawText(values[index], x, cursor + cellPaint.textSize, cellPaint)
                    } else {
                        cellPaint.textAlign = Paint.Align.RIGHT
                        current.drawText(values[index], x + column.second, cursor + cellPaint.textSize, cellPaint)
                        cellPaint.textAlign = Paint.Align.LEFT
                    }
                    x += column.second
                }
                cursor += ROW_HEIGHT
                current.drawLine(MARGIN, cursor - 2f, PAGE_WIDTH - MARGIN, cursor - 2f, rowRulePaint)
            }
            cursor += 6f
        }

        /** Закрывает отчёт: подвал на последней странице и завершение страницы. */
        fun close() {
            finishPage()
        }

        // ---- внутренние блоки --------------------------------------------------------

        private fun drawSection(text: String) {
            ensureSpace(30f)
            val current = canvas ?: return
            current.drawText(text, MARGIN, cursor + sectionPaint.textSize, sectionPaint)
            cursor += sectionPaint.textSize + 8f
        }

        private fun drawNote(text: String) {
            val current = canvas ?: return
            current.drawText(text, MARGIN, cursor + notePaint.textSize, notePaint)
            cursor += notePaint.textSize + 6f
        }

        /** Шапка таблицы: подложка, названия столбцов и линейка. */
        private fun drawTableHeader(columns: List<Pair<String, Float>>) {
            val current = canvas ?: return
            val height = ROW_HEIGHT + 4f
            current.drawRect(MARGIN, cursor, PAGE_WIDTH - MARGIN, cursor + height, headerBackgroundPaint)
            var x = MARGIN
            for ((index, column) in columns.withIndex()) {
                if (index == 0) {
                    current.drawText(column.first, x, cursor + headerPaint.textSize + 2f, headerPaint)
                } else {
                    headerPaint.textAlign = Paint.Align.RIGHT
                    current.drawText(column.first, x + column.second - 4f, cursor + headerPaint.textSize + 2f, headerPaint)
                    headerPaint.textAlign = Paint.Align.LEFT
                }
                x += column.second
            }
            cursor += height
            current.drawLine(MARGIN, cursor, PAGE_WIDTH - MARGIN, cursor, rulePaint)
            cursor += 4f
        }

        /** При нехватке места — новая страница. */
        private fun ensureSpace(required: Float) {
            if (cursor + required > PAGE_HEIGHT - MARGIN - FOOTER_SPACE) newPage()
        }

        private fun newPage() {
            finishPage()
            pageNumber += 1
            val info = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            val started = document.startPage(info)
            page = started
            canvas = started.canvas
            canvas?.drawRect(0f, 0f, PAGE_WIDTH.toFloat(), PAGE_HEIGHT.toFloat(), backgroundPaint)
            cursor = MARGIN
        }

        private fun finishPage() {
            val current = page ?: return
            val currentCanvas = current.canvas
            currentCanvas.drawLine(MARGIN, PAGE_HEIGHT - MARGIN - 2f, PAGE_WIDTH - MARGIN, PAGE_HEIGHT - MARGIN - 2f, rulePaint)
            val baseline = PAGE_HEIGHT - MARGIN + 8f
            currentCanvas.drawText(
                "Сформировано: ${formatDateTime(System.currentTimeMillis())} (UTC)",
                MARGIN,
                baseline,
                footerPaint
            )
            footerPaint.textAlign = Paint.Align.RIGHT
            currentCanvas.drawText("Стр. $pageNumber", PAGE_WIDTH - MARGIN, baseline, footerPaint)
            footerPaint.textAlign = Paint.Align.LEFT

            document.finishPage(current)
            page = null
            canvas = null
        }
    }
}

/**
 * Дробное число без разделителя разрядов и с точкой в качестве
 * десятичного знака, лишние нули отброшены.
 */
private fun formatNumber(value: Double): String {
    val text = String.format(Locale.US, "%.6f", value)
    return if (text.contains('.')) text.trimEnd('0').trimEnd('.') else text
}

/** Процент в формате `12.34 %`. */
private fun formatPercent(value: Double): String = String.format(Locale.US, "%.2f", value) + " %"

/** Дата и время в UTC в формате `29.11.2026 19:59`. */
private fun formatDateTime(millis: Long): String =
    SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date(millis))
