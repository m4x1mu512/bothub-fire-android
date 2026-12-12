package ru.bothub.fire.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Небольшое хранилище настроек: тема, язык, фоновый мониторинг, пороги новостей,
 * а также рабочее место графика (инструмент, таймфрейм, тип и индикаторы) —
 * как запоминание раскладки в TradingView, экран возвращается туда, где вы были.
 */
class Settings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("fire_settings", Context.MODE_PRIVATE)

    var themeMode: String
        get() = prefs.getString(KEY_THEME, THEME_SYSTEM) ?: THEME_SYSTEM
        set(value) = prefs.edit { putString(KEY_THEME, value) }

    var language: String
        get() = prefs.getString(KEY_LANG, "ru") ?: "ru"
        set(value) = prefs.edit { putString(KEY_LANG, value) }

    /** Держать живое соединение в фоне, чтобы алерты срабатывали мгновенно. */
    var backgroundMonitor: Boolean
        get() = prefs.getBoolean(KEY_MONITOR, true)
        set(value) = prefs.edit { putBoolean(KEY_MONITOR, value) }

    var newsAlertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_NEWS_ALERTS, true)
        set(value) = prefs.edit { putBoolean(KEY_NEWS_ALERTS, value) }

    /** Минимальная важность новости (2..5), с которой присылать уведомления. */
    var minNewsImportance: Int
        get() = prefs.getInt(KEY_NEWS_IMPORTANCE, 4)
        set(value) = prefs.edit { putInt(KEY_NEWS_IMPORTANCE, value) }

    /** Уведомлять о резком движении цены (в процентах). 0 — выключено. */
    var priceJumpThreshold: Double
        get() = prefs.getFloat(KEY_PRICE_JUMP, 5.0f).toDouble()
        set(value) = prefs.edit { putFloat(KEY_PRICE_JUMP, value.toFloat()) }

    var lastSyncAt: Long
        get() = prefs.getLong(KEY_LAST_SYNC, 0L)
        set(value) = prefs.edit { putLong(KEY_LAST_SYNC, value) }

    var offlineCacheEnabled: Boolean
        get() = prefs.getBoolean(KEY_OFFLINE, true)
        set(value) = prefs.edit { putBoolean(KEY_OFFLINE, value) }

    // ---- рабочее место графика ----------------------------------------------------

    /** Последний открытый инструмент (`CRYPTO:BTC`); пусто — ещё ничего не открывали. */
    var lastSymbolKey: String
        get() = prefs.getString(KEY_LAST_SYMBOL, "") ?: ""
        set(value) = prefs.edit { putString(KEY_LAST_SYMBOL, value) }

    /** Последний выбранный таймфрейм (`1d`, `4h`, …). */
    var lastTimeframe: String
        get() = prefs.getString(KEY_LAST_TIMEFRAME, "1d") ?: "1d"
        set(value) = prefs.edit { putString(KEY_LAST_TIMEFRAME, value) }

    /** Тип графика: [CHART_CANDLES], [CHART_LINE] или [CHART_AREA]. */
    var chartType: String
        get() = prefs.getString(KEY_CHART_TYPE, CHART_CANDLES) ?: CHART_CANDLES
        set(value) = prefs.edit { putString(KEY_CHART_TYPE, value) }

    /** Показывать ли MA20/MA50 на графике. */
    var showMovingAverages: Boolean
        get() = prefs.getBoolean(KEY_SHOW_MA, true)
        set(value) = prefs.edit { putBoolean(KEY_SHOW_MA, value) }

    /** Показывать ли подпанель объёма. */
    var showVolume: Boolean
        get() = prefs.getBoolean(KEY_SHOW_VOLUME, true)
        set(value) = prefs.edit { putBoolean(KEY_SHOW_VOLUME, value) }

    fun clearAll() = prefs.edit { clear() }

    companion object {
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"

        const val CHART_CANDLES = "candles"
        const val CHART_LINE = "line"
        const val CHART_AREA = "area"

        private const val KEY_THEME = "theme_mode"
        private const val KEY_LANG = "language"
        private const val KEY_MONITOR = "background_monitor"
        private const val KEY_NEWS_ALERTS = "news_alerts"
        private const val KEY_NEWS_IMPORTANCE = "news_importance"
        private const val KEY_PRICE_JUMP = "price_jump"
        private const val KEY_LAST_SYNC = "last_sync"
        private const val KEY_OFFLINE = "offline_cache"
        private const val KEY_LAST_SYMBOL = "chart_last_symbol"
        private const const KEY_LAST_TIMEFRAME_PLACEHOLDER = ""
        private const val KEY_LAST_TIMEFRAME = "chart_last_timeframe"
        private const val KEY_CHART_TYPE = "chart_type"
        private const val KEY_SHOW_MA = "chart_show_ma"
        private const val KEY_SHOW_VOLUME = "chart_show_volume"
    }
}
