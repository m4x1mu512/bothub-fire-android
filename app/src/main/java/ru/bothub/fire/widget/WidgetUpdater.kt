package ru.bothub.fire.widget

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ru.bothub.fire.App
import java.util.concurrent.TimeUnit

/**
 * Обновление виджета: разовая перерисовка и периодический фоновый опрос.
 */
object WidgetUpdater {

    /** Уникальное имя периодической задачи — не даёт задвоить запрос. */
    private const val PERIODIC_WORK_NAME = "bothub-fire-widget-refresh"

    /** Как часто обновляем виджет, минут. */
    private const val PERIOD_MINUTES = 30L

    /** Перерисовать все виджеты: обвязку и строки списка. */
    fun requestUpdate(context: Context) {
        QuoteWidgetProvider.requestUpdate(context)
    }

    /** Поставить периодическую задачу обновления виджета. */
    fun schedulePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<WidgetRefreshWorker>(
            PERIOD_MINUTES,
            TimeUnit.MINUTES
        ).build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    /** Отменить периодическую задачу обновления виджета. */
    fun cancelPeriodic(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(PERIODIC_WORK_NAME)
    }
}

/**
 * Фоновая задача: обновляет котировки из сети и перерисовывает виджеты.
 *
 * Сеть может отсутствовать — тогда остаются данные из локального кэша,
 * а задача всё равно считается успешной.
 */
class WidgetRefreshWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val appContext = applicationContext
        val app = appContext as? App ?: return Result.failure()

        runCatching {
            val keys = app.container.market.watchlist().map { it.symbolKey }
            if (keys.isNotEmpty()) app.container.market.refreshQuotes(keys)
        }

        QuoteWidgetProvider.updateWidgets(appContext)
        return Result.success()
    }
}
