package ru.bothub.fire.web

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface

/**
 * Мост между страницей сайта и нативными экранами приложения.
 *
 * Страница может вызвать нативный код (длинное нажатие на котировку открывает
 * нативный диалог оповещения), а приложение — вызвать страницу
 * (`evaluateJavascript`) за текущим тикером.
 *
 * Методы `@JavascriptInterface` вызываются вне основного потока, поэтому всё
 * выполнение переносится на него.
 */
class FireBridge(private val host: Host) {

    interface Host {
        /** Длинное нажатие на элемент с котировкой. */
        fun onTickerLongPressed(symbolKey: String, symbolName: String)

        /** Сообщение пользователю. */
        fun onNativeToast(message: String)
    }

    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun tickerLongPressed(symbolKey: String, symbolName: String) {
        if (symbolKey.isBlank()) return
        main.post { host.onTickerLongPressed(symbolKey, symbolName) }
    }

    @JavascriptInterface
    fun toast(message: String) {
        main.post { host.onNativeToast(message) }
    }

    @JavascriptInterface
    fun appVersion(): String = ru.bothub.fire.BuildConfig.VERSION_NAME
}
