package ru.bothub.fire.widget

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import android.widget.RemoteViewsService.RemoteViewsFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import ru.bothub.fire.App
import ru.bothub.fire.R
import ru.bothub.fire.data.model.Quote
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs

/**
 * Сервис строк виджета: система спрашивает у него [RemoteViews] для каждой строки списка.
 *
 * Данные берутся из списка наблюдения и кэша котировок, поэтому виджет работает
 * даже без сети (показывает последние известные значения).
 */
class QuoteWidgetService : RemoteViewsService() {

    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        QuoteWidgetFactory(applicationContext)
}

/**
 * Фабрика строк списка наблюдения.
 *
 * Данные кешируются в поле и обновляются в [onDataSetChanged]; синхронные
 * вызовы репозитория допустимы — фабрика работает вне главного потока UI.
 */
internal class QuoteWidgetFactory(private val context: Context) : RemoteViewsFactory {

    /** Актуальные строки списка. */
    private var rows: List<WidgetRow> = emptyList()

    override fun onCreate() {
        rows = loadRows()
    }

    override fun onDataSetChanged() {
        rows = loadRows()
    }

    override fun getCount(): Int = rows.size

    override fun getViewAt(position: Int): RemoteViews {
        val row = rows.getOrNull(position) ?: return loadingView()
        val views = RemoteViews(context.packageName, R.layout.widget_quote_item)
        views.setTextViewText(R.id.widget_item_name, row.name)
        views.setTextViewText(R.id.widget_item_price, row.price)
        views.setTextViewText(R.id.widget_item_change, row.change)
        views.setTextColor(R.id.widget_item_change, changeColor(row.direction))
        return views
    }

    override fun getLoadingView(): RemoteViews = loadingView()

    override fun onDestroy() {
        rows = emptyList()
    }

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = true

    /** Читаем список наблюдения и котировки из кэша. */
    private fun loadRows(): List<WidgetRow> = runBlocking(Dispatchers.IO) {
        WidgetRows.load(context)
    }

    /** Заглушка на время загрузки данных. */
    private fun loadingView(): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_quote_item)
        views.setTextViewText(R.id.widget_item_name, "…")
        views.setTextViewText(R.id.widget_item_price, "…")
        views.setTextViewText(R.id.widget_item_change, "")
        return views
    }
}

/** Строка списка наблюдения, готовая к показу. */
internal data class WidgetRow(
    val name: String,
    val price: String,
    val change: String,
    val direction: Int
)

/**
 * Данные для виджета: список наблюдения плюс котировки из локального кэша.
 */
internal object WidgetRows {

    /**
     * Собирает строки по списку наблюдения. Инструмент без котировки в кэше
     * показывается с прочерками — так видно, что цена ещё не приходила.
     */
    suspend fun load(context: Context): List<WidgetRow> {
        val app = context.applicationContext as? App ?: return emptyList()
        val market = app.container.market
        val items = market.watchlist()
        if (items.isEmpty()) return emptyList()
        val quotes = market.cachedQuotes(items.map { it.symbolKey }).associateBy { it.key }
        return items.map { item ->
            val quote = quotes[item.symbolKey]
            WidgetRow(
                name = item.symbolName.ifBlank { item.symbolKey },
                price = formatPrice(quote),
                change = formatChange(quote),
                direction = quote?.direction ?: 0
            )
        }
    }
}

/** Цена: число знаков зависит от масштаба значения. */
internal fun formatPrice(quote: Quote?): String {
    if (quote == null) return NO_VALUE
    val price = quote.price
    if (price.isNaN() || price.isInfinite()) return NO_VALUE
    val pattern = when {
        abs(price) >= 1.0 -> "#,##0.####"
        abs(price) >= 0.0001 -> "0.########"
        else -> "0.##########"
    }
    val formatter = DecimalFormat(pattern, DecimalFormatSymbols(Locale.US)).apply {
        roundingMode = RoundingMode.HALF_UP
    }
    val currency = quote.currency?.takeIf { it.isNotBlank() }
    return if (currency != null) "${formatter.format(price)} $currency" else formatter.format(price)
}

/** Изменение в процентах со знаком: «+1.84%». */
internal fun formatChange(quote: Quote?): String {
    val percent = quote?.changePct ?: return NO_VALUE
    if (percent.isNaN() || percent.isInfinite()) return NO_VALUE
    return String.format(Locale.US, "%+.2f%%", percent)
}

/** Цвет изменения: рост — зелёный, падение — красный, иначе серый. */
internal fun changeColor(direction: Int): Int = when {
    direction > 0 -> COLOR_UP
    direction < 0 -> COLOR_DOWN
    else -> COLOR_FLAT
}

/** Прочерк вместо значения, которого ещё нет. */
private const val NO_VALUE = "—"

/** Рост: зелёный #2E7D32. */
private val COLOR_UP = Color.parseColor("#2E7D32")

/** Падение: красный #C62828. */
private val COLOR_DOWN = Color.parseColor("#C62828")

/** Без изменений: серый #757575. */
private val COLOR_FLAT = Color.parseColor("#757575")
