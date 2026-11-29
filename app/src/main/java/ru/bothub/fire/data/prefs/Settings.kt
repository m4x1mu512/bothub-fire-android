package ru.bothub.fire.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** Небольшое хранилище настроек: тема, язык, фоновый мониторинг, пороги новостей. */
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

    fun clearAll() = prefs.edit { clear() }

    companion object {
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"

        private const val KEY_THEME = "theme_mode"
        private const val KEY_LANG = "language"
        private const val KEY_MONITOR = "background_monitor"
        private const val KEY_NEWS_ALERTS = "news_alerts"
        private const val KEY_NEWS_IMPORTANCE = "news_importance"
        private const val KEY_PRICE_JUMP = "price_jump"
        private const val KEY_LAST_SYNC = "last_sync"
        private const val KEY_OFFLINE = "offline_cache"
    }
}
