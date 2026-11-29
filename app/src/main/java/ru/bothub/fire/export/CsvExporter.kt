package ru.bothub.fire.export

import android.content.Context
import ru.bothub.fire.data.model.Candle
import ru.bothub.fire.data.model.Quote
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Выгрузка рыночных данных в CSV.
 *
 * Формат: разделитель «;», кодировка UTF-8 с BOM — Excel на Windows открывает
 * такой файл без мастера импорта и не ломает кириллицу.
 */
object CsvExporter {

    /** Знак порядка байтов (BOM) для UTF-8 — по нему Excel определяет кодировку. */
    private const val BOM = "\uFEFF"

    /** Разделитель столбцов. */
    private const val SEPARATOR = ";"

    /** Конец строки — как ожидает Excel. */
    private const val LINE_END = "\r\n"

    /** Заголовок таблицы свечей. */
    private const val HEADER_CANDLES = "время;открытие;максимум;минимум;закрытие;объём"

    /** Заголовок таблицы котировок. */
    private const val HEADER_QUOTES = "ключ;инструмент;цена;изменение %;направление;время"

    /**
     * Свечи в виде CSV-текста (с BOM и заголовком).
     * Время — ISO-8601 в UTC, числа — в формате `Locale.US` без разделителя разрядов.
     */
    fun candles(candles: List<Candle>): String {
        val format = isoFormatter()
        val builder = StringBuilder(BOM)
        builder.append(HEADER_CANDLES).append(LINE_END)
        for (candle in candles) {
            builder.append(escape(format.format(Date(candle.time)))).append(SEPARATOR)
            builder.append(escape(number(candle.open))).append(SEPARATOR)
            builder.append(escape(number(candle.high))).append(SEPARATOR)
            builder.append(escape(number(candle.low))).append(SEPARATOR)
            builder.append(escape(number(candle.close))).append(SEPARATOR)
            builder.append(escape(number(candle.volume))).append(LINE_END)
        }
        return builder.toString()
    }

    /**
     * Котировки в виде CSV-текста (с BOM и заголовком).
     * Направление кодируется числом: -1 — падение, 0 — без изменений, 1 — рост.
     */
    fun quotes(quotes: List<Quote>): String {
        val format = isoFormatter()
        val builder = StringBuilder(BOM)
        builder.append(HEADER_QUOTES).append(LINE_END)
        for (quote in quotes) {
            builder.append(escape(quote.key)).append(SEPARATOR)
            builder.append(escape(quote.symbol)).append(SEPARATOR)
            builder.append(escape(number(quote.price))).append(SEPARATOR)
            builder.append(escape(quote.changePct?.let { number(it) } ?: "")).append(SEPARATOR)
            builder.append(escape(quote.direction.toString())).append(SEPARATOR)
            builder.append(escape(format.format(Date(quote.updatedAt)))).append(LINE_END)
        }
        return builder.toString()
    }

    /**
     * Записывает текст в файл в каталоге экспорта
     * ([Context.getExternalFilesDir] с подкаталогом `exports`) и возвращает файл.
     */
    fun write(context: Context, fileName: String, content: String): File {
        val file = File(exportDir(context), safeFileName(fileName))
        FileOutputStream(file).use { output ->
            OutputStreamWriter(output, Charsets.UTF_8).use { writer ->
                writer.write(content)
            }
        }
        return file
    }

    /** Каталог для экспортируемых файлов (с запасным вариантом во внутреннем хранилище). */
    internal fun exportDir(context: Context): File {
        val external = context.getExternalFilesDir(EXPORTS_DIR)
        val dir = external ?: File(context.filesDir, EXPORTS_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Приводит имя файла к безопасному виду: без путей и запрещённых символов. */
    internal fun safeFileName(name: String): String {
        val cleaned = name.trim().replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
        return when {
            cleaned.isEmpty() -> DEFAULT_FILE_NAME
            cleaned == "." || cleaned == ".." -> DEFAULT_FILE_NAME
            else -> cleaned
        }
    }

    /** ISO-8601 в UTC. */
    private fun isoFormatter(): SimpleDateFormat =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

    /**
     * Дробное число без разделителя разрядов и с точкой в качестве
     * десятичного знака, лишние нули отброшены.
     */
    private fun number(value: Double): String {
        val text = String.format(Locale.US, "%.8f", value)
        return if (text.contains('.')) text.trimEnd('0').trimEnd('.') else text
    }

    /**
     * Экранирование по правилам CSV: значение с разделителем, кавычками
     * или переводом строки оборачивается в кавычки, кавычки внутри удваиваются.
     */
    private fun escape(value: String): String {
        val needsQuotes = value.any { it == ';' || it == '"' || it == '\n' || it == '\r' }
        if (!needsQuotes) return value
        return "\"" + value.replace("\"", "\"\"") + "\""
    }

    /** Название подкаталога экспорта во внешнем хранилище. */
    private const val EXPORTS_DIR = "exports"

    /** Имя файла по умолчанию, если переданное имя некорректно. */
    private const val DEFAULT_FILE_NAME = "export.csv"
}
