package ru.bothub.fire.notify

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ru.bothub.fire.App
import java.util.concurrent.TimeUnit

/**
 * Периодическая проверка ценовых оповещений.
 *
 * Работает как страховка: даже если фоновое живое соединение выключено,
 * раз в 15 минут котировки опрашиваются по REST и условия проверяются.
 */
class PriceAlertWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? App ?: return Result.success()
        val container = app.container
        val alerts = container.alerts.enabled()
        if (alerts.isEmpty()) return Result.success()

        val keys = alerts.map { it.symbolKey }.distinct()
        val quotes = container.market.refreshQuotes(keys)
        if (quotes.isEmpty()) return Result.retry()

        val triggers = AlertEvaluator.evaluate(alerts, quotes)
        triggers.forEach { trigger ->
            container.notifier.notifyPriceAlert(trigger.alert, trigger.quote)
            container.alerts.markTriggered(trigger.alert.id)
            if (!trigger.alert.repeat) {
                container.alerts.save(trigger.alert.copy(enabled = false))
            }
        }

        // Резкие движения цены без заданного порога — отдельный тип уведомления.
        val jumpThreshold = container.settings.priceJumpThreshold
        if (jumpThreshold > 0) {
            quotes.forEach { quote ->
                val change = quote.changePct ?: return@forEach
                if (kotlin.math.abs(change) >= jumpThreshold) {
                    container.notifier.notifyPriceJump(quote, change)
                }
            }
        }
        return Result.success()
    }
}

/**
 * Проверка важных новостей рынка: всё, что важнее заданного порога
 * и ещё не показывалось, приходит отдельным уведомлением.
 */
class NewsAlertWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? App ?: return Result.success()
        val container = app.container
        if (!container.settings.newsAlertsEnabled) return Result.success()

        val stories = container.news.fetch(
            minImportance = container.settings.minNewsImportance
        )
        if (stories.isEmpty()) return Result.success()

        val fresh = stories.filterNot { container.news.isSeen(it.id) }
        fresh.forEach { story ->
            container.notifier.notifyNews(story)
        }
        container.news.markSeen(stories.map { it.id })
        return Result.success()
    }
}

/** Планировщик фоновых проверок. */
object AlertScheduler {
    private const val WORK_ALERTS = "fire_price_alerts"
    private const val WORK_NEWS = "fire_news_alerts"

    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context)
        val alerts = PeriodicWorkRequestBuilder<PriceAlertWorker>(15, TimeUnit.MINUTES).build()
        val news = PeriodicWorkRequestBuilder<NewsAlertWorker>(30, TimeUnit.MINUTES).build()
        wm.enqueueUniquePeriodicWork(WORK_ALERTS, ExistingPeriodicWorkPolicy.UPDATE, alerts)
        wm.enqueueUniquePeriodicWork(WORK_NEWS, ExistingPeriodicWorkPolicy.UPDATE, news)
    }

    fun cancel(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(WORK_ALERTS)
        wm.cancelUniqueWork(WORK_NEWS)
    }
}
