package ru.bothub.fire.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import ru.bothub.fire.App
import ru.bothub.fire.R

/**
 * Виджет «BotHub FiRe» на главном экране: список наблюдения с котировками.
 *
 * Обязанности разделены:
 *  - провайдер (этот класс) держит «обвязку» виджета: заголовок, кнопку обновления
 *    и пустое состояние;
 *  - [QuoteWidgetService] отдаёт строки списка через
 *    [android.widget.RemoteViewsService.RemoteViewsFactory].
 */
class QuoteWidgetProvider : AppWidgetProvider() {

    /** Система просит перерисовать виджет(ы): обновляем обвязку и данные списка. */
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        val appContext = context.applicationContext
        val app = appContext as? App ?: return
        // onUpdate приходит в главный поток, поэтому данные читаем в фоне.
        app.container.scope.launch(Dispatchers.IO) {
            val rows = WidgetRows.load(appContext)
            appWidgetIds.forEach { id ->
                appWidgetManager.updateAppWidget(id, WidgetViews.chrome(appContext, id, rows.isEmpty()))
            }
            appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetIds, R.id.widget_list)
        }
    }

    /** Нажатие кнопки обновления: тянем котировки из сети и перерисовываем виджет. */
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_REFRESH) return

        val appContext = context.applicationContext
        val app = appContext as? App ?: return

        // goAsync() держит процесс живым, пока обновляются котировки.
        val pending = goAsync()
        app.container.scope.launch(Dispatchers.IO) {
            try {
                refreshQuotes(app)
                updateWidgets(appContext)
            } finally {
                pending.finish()
            }
        }
    }

    /** Первый виджет появился на экране — включаем периодическое обновление. */
    override fun onEnabled(context: Context) {
        WidgetUpdater.schedulePeriodic(context)
    }

    /** Последний виджет удалён — периодическое обновление больше не нужно. */
    override fun onDisabled(context: Context) {
        WidgetUpdater.cancelPeriodic(context)
    }

    companion object {
        /** Действие кнопки обновления виджета. */
        const val ACTION_REFRESH = "ru.bothub.fire.widget.action.REFRESH"

        /** Сколько ждём ответа сети при нажатии кнопки обновления, мс. */
        private const val NETWORK_TIMEOUT_MS = 8_000L

        /** Перерисовать все виджеты: обвязку и строки списка. */
        fun requestUpdate(context: Context) {
            val appContext = context.applicationContext
            val app = appContext as? App ?: return
            app.container.scope.launch(Dispatchers.IO) { updateWidgets(appContext) }
        }

        /** Обновление всех экземпляров виджета. */
        internal suspend fun updateWidgets(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, QuoteWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val rows = WidgetRows.load(context)
            ids.forEach { id ->
                manager.updateAppWidget(id, WidgetViews.chrome(context, id, rows.isEmpty()))
            }
            manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
        }

        /** Подтягиваем котировки из сети; без сети остаются данные из кэша. */
        private suspend fun refreshQuotes(app: App) {
            val market = app.container.market
            runCatching {
                val keys = market.watchlist().map { it.symbolKey }
                if (keys.isEmpty()) return@runCatching
                withTimeoutOrNull(NETWORK_TIMEOUT_MS) { market.refreshQuotes(keys) }
            }
        }
    }
}

/**
 * Сборка «обвязки» виджета: заголовок, кнопка обновления, пустое состояние.
 * Содержимое списка отдаёт сервис, поэтому здесь оно не заполняется.
 */
internal object WidgetViews {

    /** Разметка виджета с учётом того, есть ли строки в списке наблюдения. */
    fun chrome(context: Context, appWidgetId: Int, isEmpty: Boolean): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_quote)
        views.setOnClickPendingIntent(R.id.widget_refresh, refreshIntent(context, appWidgetId))
        views.setViewVisibility(R.id.widget_list, if (isEmpty) View.GONE else View.VISIBLE)
        views.setViewVisibility(R.id.widget_empty, if (isEmpty) View.VISIBLE else View.GONE)
        return views
    }

    /** PendingIntent кнопки обновления — свой для каждого экземпляра виджета. */
    fun refreshIntent(context: Context, appWidgetId: Int): PendingIntent {
        val intent = Intent(context, QuoteWidgetProvider::class.java).apply {
            action = QuoteWidgetProvider.ACTION_REFRESH
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            // Свой data URI — чтобы PendingIntent экземпляров виджета не совпадали.
            data = Uri.parse("bothub-fire://widget/$appWidgetId")
        }
        return PendingIntent.getBroadcast(
            context,
            appWidgetId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
