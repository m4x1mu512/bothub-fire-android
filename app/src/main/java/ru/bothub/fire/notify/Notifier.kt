package ru.bothub.fire.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import ru.bothub.fire.MainActivity
import ru.bothub.fire.R
import ru.bothub.fire.data.model.NewsStory
import ru.bothub.fire.data.model.PriceAlert
import ru.bothub.fire.data.model.Quote
import java.util.Locale

/**
 * Единая точка показа уведомлений: три канала, отдельные идентификаторы
 * и переход в нужный экран приложения по нажатию.
 */
class Notifier(private val context: Context) {

    private val manager = NotificationManagerCompat.from(context)

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PRICE,
                "Ценовые оповещения",
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = "Срабатывание заданных вами ценовых уровней" }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_NEWS,
                "Важные изменения",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Существенные новости и резкие движения цены" }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_GENERAL,
                "Общие",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Служебные сообщения приложения" }
        )
    }

    /** Сработал пользовательский порог цены. */
    fun notifyPriceAlert(alert: PriceAlert, quote: Quote) {
        val text = when (alert.condition) {
            ru.bothub.fire.data.model.AlertCondition.ABOVE ->
                "Цена ${alert.symbolName} поднялась выше ${formatPrice(alert.targetPrice)}"
            ru.bothub.fire.data.model.AlertCondition.BELOW ->
                "Цена ${alert.symbolName} опустилась ниже ${formatPrice(alert.targetPrice)}"
            ru.bothub.fire.data.model.AlertCondition.CHANGE_UP ->
                "Изменение ${alert.symbolName} превысило +${formatPrice(alert.changePct ?: alert.targetPrice)}%"
            ru.bothub.fire.data.model.AlertCondition.CHANGE_DOWN ->
                "Изменение ${alert.symbolName} превысило −${formatPrice(alert.changePct ?: alert.targetPrice)}%"
        }
        val now = quote.price
        show(
            id = alert.id.hashCode(),
            channel = CHANNEL_PRICE,
            title = "${alert.symbolName}: ${formatPrice(now)}",
            text = text + (alert.note?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""),
            deepLink = Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_CHARTS)
                .putExtra(MainActivity.EXTRA_SYMBOL, alert.symbolKey)
        )
    }

    /** Важная новость рынка. */
    fun notifyNews(story: NewsStory) {
        show(
            id = story.id.toInt(),
            channel = CHANNEL_NEWS,
            title = story.title,
            text = buildString {
                append(story.summary.take(180).replace('\n', ' '))
                if (story.tickers.isNotEmpty()) append("  ·  ${story.tickers.joinToString(", ")}")
            },
            deepLink = Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_ALERTS)
        )
    }

    /** Резкое движение цены без заданного пользователем порога. */
    fun notifyPriceJump(quote: Quote, changePct: Double) {
        val sign = if (changePct >= 0) "+" else "−"
        show(
            id = ("jump_${quote.key}").hashCode(),
            channel = CHANNEL_NEWS,
            title = "${quote.symbol}: резкое движение $sign${formatPrice(kotlin.math.abs(changePct))}%",
            text = "Текущая цена ${formatPrice(quote.price)}",
            deepLink = Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_CHARTS)
                .putExtra(MainActivity.EXTRA_SYMBOL, quote.key)
        )
    }

    fun notifyMessage(
        title: String,
        text: String,
        channel: String = CHANNEL_GENERAL,
        deepLink: Intent? = null
    ) {
        show(
            id = (title + text).hashCode(),
            channel = channel,
            title = title,
            text = text,
            deepLink = deepLink ?: Intent(context, MainActivity::class.java)
        )
    }

    private fun show(
        id: Int,
        channel: String,
        title: String,
        text: String,
        deepLink: Intent
    ) {
        ensureChannels()
        val pending = PendingIntent.getActivity(
            context, id, deepLink,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(
                if (channel == CHANNEL_PRICE) NotificationCompat.PRIORITY_HIGH
                else NotificationCompat.PRIORITY_DEFAULT
            )
            .setCategory(
                if (channel == CHANNEL_PRICE) NotificationCompat.CATEGORY_EVENT
                else NotificationCompat.CATEGORY_RECOMMENDATION
            )
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        runCatching { manager.notify(id, notification) }
    }

    companion object {
        const val CHANNEL_PRICE = "price_alerts"
        const val CHANNEL_NEWS = "market_news"
        const val CHANNEL_GENERAL = "general"

        /** Число в русском формате: 60 427,11 (разряды — пробелом, запятая — десятичная). */
        fun formatPrice(value: Double): String {
            val abs = kotlin.math.abs(value)
            val pattern = when {
                abs >= 1000 -> "#,##0.##"
                abs >= 1 -> "#,##0.####"
                else -> "0.######"
            }
            val formatter = java.text.DecimalFormat(pattern, java.text.DecimalFormatSymbols(Locale("ru", "RU")))
            return formatter.format(value)
        }
    }
}
