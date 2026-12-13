package ru.bothub.fire

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.fragment.app.Fragment
import ru.bothub.fire.data.prefs.Settings
import ru.bothub.fire.databinding.ActivityMainBinding
import ru.bothub.fire.ui.alerts.AlertsFragment
import ru.bothub.fire.ui.charts.ChartsFragment
import ru.bothub.fire.ui.settings.SettingsFragment
import ru.bothub.fire.web.WebFragment

/**
 * Главный экран: по умолчанию — графики в духе TradingView (живая цена,
 * таймфреймы, индикаторы), плюс живая лента сайта (WebView), оповещения
 * и настройки.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)

        val container = (application as App).container
        applyTheme(container.settings.themeMode)

        // Фоновый мониторинг котировок держит живое соединение — без него
        // оповещения о ценовых уровнях срабатывают только по таймеру.
        if (container.settings.backgroundMonitor) {
            ru.bothub.fire.notify.LiveMonitorService.start(this)
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_feed -> show(TAG_FEED, WebFragment())
                R.id.nav_charts -> show(TAG_CHARTS, ChartsFragment())
                R.id.nav_alerts -> show(TAG_ALERTS, AlertsFragment())
                R.id.nav_settings -> show(TAG_SETTINGS, SettingsFragment())
                else -> return@setOnItemSelectedListener false
            }
            true
        }

        if (savedInstanceState == null) {
            // Стартовый экран — графики: это главный рабочий инструмент,
            // лента сайта остаётся одной вкладкой ниже.
            binding.bottomNav.selectedItemId = R.id.nav_charts
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** Переход по ссылке из уведомления: нужная вкладка и инструмент. */
    private fun handleIntent(intent: Intent?) {
        val source = intent ?: return
        val tab = source.getStringExtra(EXTRA_TAB) ?: return
        val symbol = source.getStringExtra(EXTRA_SYMBOL)
        when (tab) {
            TAB_CHARTS -> {
                binding.bottomNav.selectedItemId = R.id.nav_charts
                symbol?.let { (supportFragmentManager.findFragmentByTag(TAG_CHARTS) as? ChartsFragment)?.showSymbol(it) }
            }
            TAB_ALERTS -> binding.bottomNav.selectedItemId = R.id.nav_alerts
            TAB_FEED -> binding.bottomNav.selectedItemId = R.id.nav_feed
        }
    }

    private fun show(tag: String, fragment: Fragment) {
        val manager = supportFragmentManager
        manager.beginTransaction().apply {
            manager.fragments.forEach { hide(it) }
            val existing = manager.findFragmentByTag(tag)
            if (existing == null) {
                add(R.id.fragment_container, fragment, tag)
            } else {
                show(existing)
            }
            commitNow()
        }
        supportActionBar?.title = getString(
            when (tag) {
                TAG_FEED -> R.string.tab_feed
                TAG_CHARTS -> R.string.tab_charts
                TAG_ALERTS -> R.string.tab_alerts
                TAG_SETTINGS -> R.string.tab_settings
                else -> R.string.app_name
            }
        )
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        val host = supportFragmentManager.findFragmentByTag(TAG_FEED) as? WebFragment
        return when (item.itemId) {
            R.id.action_refresh -> {
                host?.refresh()
                true
            }
            R.id.action_theme -> {
                toggleTheme()
                true
            }
            R.id.action_watchlist -> {
                host?.addCurrentToWatchlist()
                true
            }
            R.id.action_alert -> {
                host?.createAlertForCurrent()
                true
            }
            R.id.action_export -> {
                host?.exportCurrent()
                true
            }
            R.id.action_share -> {
                host?.shareCurrent()
                true
            }
            R.id.action_open_in_browser -> {
                host?.openInBrowser()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    /** Переключение темы: система → светлая → тёмная → система. */
    fun toggleTheme() {
        val settings = (application as App).container.settings
        val next = when (settings.themeMode) {
            Settings.THEME_SYSTEM -> Settings.THEME_LIGHT
            Settings.THEME_LIGHT -> Settings.THEME_DARK
            else -> Settings.THEME_SYSTEM
        }
        settings.themeMode = next
        applyTheme(next)
        applyThemeToPage(next)
    }

    /** Применяет тему к странице сайта, открытой во вкладке «Лента». */
    fun applyThemeToPage(mode: String) {
        (supportFragmentManager.findFragmentByTag(TAG_FEED) as? WebFragment)?.applyThemeToPage(mode)
    }

    private fun applyTheme(mode: String) {
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                Settings.THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
                Settings.THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    companion object {
        const val EXTRA_TAB = "extra_tab"
        const val EXTRA_SYMBOL = "extra_symbol"

        const val TAB_FEED = "feed"
        const val TAB_CHARTS = "charts"
        const val TAB_ALERTS = "alerts"
        const val TAB_SETTINGS = "settings"

        private const val TAG_FEED = "frag_feed"
        private const val TAG_CHARTS = "frag_charts"
        private const val TAG_ALERTS = "frag_alerts"
        private const val TAG_SETTINGS = "frag_settings"

    }
}
