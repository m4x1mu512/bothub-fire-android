package ru.bothub.fire.notify

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import ru.bothub.fire.App
import ru.bothub.fire.MainActivity
import ru.bothub.fire.R
import ru.bothub.fire.widget.WidgetUpdater

/**
 * Фоновый «дежурный» режим: держит живое WebSocket-соединение, чтобы
 * пользовательские ценовые оповещения срабатывали мгновенно, а не раз в 15 минут.
 *
 * Служба включается тумблером в настройках и показывает своё постоянное
 * уведомление — как положено для foreground-службы.
 */
class LiveMonitorService : LifecycleService() {

    override fun onCreate() {
        super.onCreate()
        val app = applicationContext as? App ?: return
        val container = app.container
        container.notifier.ensureChannels()
        startForegroundCompat()

        lifecycleScope.launch {
            // Подписка: все инструменты из оповещений и списка наблюдения.
            val keys = (container.alerts.enabled().map { it.symbolKey } +
                    container.market.watchlist().map { it.symbolKey })
                .distinct()
            container.liveFeed.subscribe(OWNER_MONITOR, keys)

            container.liveFeed.ticks.collect { tick ->
                val alerts = container.alerts.enabled()
                val triggers = AlertEvaluator.evaluate(alerts, listOf(tick.quote))
                triggers.forEach { trigger ->
                    container.notifier.notifyPriceAlert(trigger.alert, trigger.quote)
                    container.alerts.markTriggered(trigger.alert.id)
                    if (!trigger.alert.repeat) {
                        container.alerts.save(trigger.alert.copy(enabled = false))
                    }
                }
                val threshold = container.settings.priceJumpThreshold
                val change = tick.quote.changePct
                if (threshold > 0 && change != null && kotlin.math.abs(change) >= threshold) {
                    container.notifier.notifyPriceJump(tick.quote, change)
                }
                WidgetUpdater.requestUpdate(this@LiveMonitorService)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        (applicationContext as? App)?.container?.liveFeed?.unsubscribe(OWNER_MONITOR)
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val pending = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, Notifier.CHANNEL_GENERAL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Мониторинг котировок включён")
            .setContentText("Оповещения о ценовых уровнях приходят мгновенно")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setContentIntent(pending)
            .build()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else 0
        )
    }

    companion object {
        private const val NOTIFICATION_ID = 4711
        private const val OWNER_MONITOR = "monitor"
        const val ACTION_STOP = "ru.bothub.fire.action.STOP_MONITOR"

        fun start(context: Context) {
            val intent = Intent(context, LiveMonitorService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, LiveMonitorService::class.java).setAction(ACTION_STOP)
            )
        }
    }
}
