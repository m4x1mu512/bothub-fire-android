package ru.bothub.fire.notify

import android.app.Service
import android.content.Intent
import android.os.IBinder
import ru.bothub.fire.App
import ru.bothub.fire.MainActivity

/**
 * Приём push-сообщений Firebase Cloud Messaging.
 *
 * Служба сделана обычной, а не [com.google.firebase.messaging.FirebaseMessagingService],
 * чтобы приложение продолжало работать, когда Firebase не настроен: при
 * отсутствии конфигурации FCM просто не присылает сообщений, а сервис
 * не падает на пустом `Default FirebaseApp`.
 *
 * Ожидаемые ключи payload: `title`, `body`, `type` (`news` | `price` | `jump`),
 * `symbol`, `url`.
 */
class PushMessagingService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val extras = intent?.extras ?: run {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val title = extras.getString("title").orEmpty().ifBlank { "BotHub FiRe" }
        val body = extras.getString("body").orEmpty()
        val symbol = extras.getString("symbol").orEmpty()
        val url = extras.getString("url").orEmpty()

        val app = applicationContext as? App
        val notifier = app?.container?.notifier ?: Notifier(this)

        val channel = when (extras.getString("type")) {
            "price" -> Notifier.CHANNEL_PRICE
            "jump" -> Notifier.CHANNEL_NEWS
            else -> Notifier.CHANNEL_NEWS
        }

        val deepLink = android.content.Intent(this, MainActivity::class.java).apply {
            if (symbol.isNotBlank()) {
                putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_CHARTS)
                putExtra(MainActivity.EXTRA_SYMBOL, symbol)
            }
        }

        if (body.isBlank()) {
            notifier.notifyMessage(title, "Нажмите, чтобы открыть приложение", channel, deepLink)
        } else {
            notifier.notifyMessage(title, body, channel, deepLink)
        }

        // Ссылка из push открывается внутри приложения
        if (url.isNotBlank()) {
            runCatching {
                val intent = android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(url)
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            }
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
