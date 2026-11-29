package ru.bothub.fire.export

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.bothub.fire.App
import ru.bothub.fire.data.model.Quote
import java.io.File

/**
 * Экспорт данных для глубокой аналитики: CSV для таблиц и PDF для отчёта.
 *
 * Файлы кладутся в `getExternalFilesDir("exports")` — пользователь видит их
 * в «Файлы → Android → data → ru.bothub.fire → files → exports», а кнопка
 * «Поделиться» отдаёт их через FileProvider.
 */
object ExportActions {

    /** Экспорт одного инструмента: свечи + текущая котировка, CSV и PDF. */
    suspend fun exportSymbol(context: Context, symbolKey: String, title: String): File? =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext as? App ?: return@withContext null
            val container = app.container
            runCatching {
                val info = container.market.symbol(symbolKey)
                val series = container.market.candles(info, info.defaultTimeframe)
                val quotes = container.market.quotes(listOf(info.quoteKey))
                val stamp = stamp()

                val csvName = "${safe(info.symbol)}_${info.defaultTimeframe}_$stamp.csv"
                CsvExporter.write(context, csvName, CsvExporter.candles(series.candles))

                val pdfName = "${safe(info.symbol)}_${info.defaultTimeframe}_$stamp.pdf"
                val pdf = PdfExporter.export(
                    context = context,
                    fileName = pdfName,
                    title = title.ifBlank { info.name },
                    subtitle = "${info.symbol} · ${info.defaultTimeframe} · BotHub FiRe",
                    candles = series.candles,
                    quotes = quotes
                )
                pdf
            }.getOrNull()
        }

    /** Экспорт всех котировок списка наблюдения в CSV. */
    suspend fun exportWatchlist(context: Context): File? = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? App ?: return@withContext null
        val container = app.container
        runCatching {
            val items = container.market.watchlist()
            val quotes: List<Quote> = container.market.quotes(items.map { it.symbolKey })
            CsvExporter.write(context, "watchlist_${stamp()}.csv", CsvExporter.quotes(quotes))
        }.getOrNull()
    }

    /** Отдаёт файл системе: «Поделиться», «Открыть в…». */
    fun share(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (file.name.endsWith(".pdf")) "application/pdf" else "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Экспорт данных"))
    }

    private fun stamp(): String =
        java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.US)
            .format(java.util.Date())

    private fun safe(value: String): String =
        value.replace(Regex("[^A-Za-z0-9_-]"), "_")
}
