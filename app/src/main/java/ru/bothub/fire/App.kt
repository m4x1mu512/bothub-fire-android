package ru.bothub.fire

import android.app.Application
import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import ru.bothub.fire.data.db.AppDatabase
import ru.bothub.fire.data.net.LiveFeed
import ru.bothub.fire.data.net.McpClient
import ru.bothub.fire.data.net.RestClient
import ru.bothub.fire.data.prefs.Settings
import ru.bothub.fire.data.repo.AlertRepository
import ru.bothub.fire.data.repo.MarketRepository
import ru.bothub.fire.data.repo.NewsRepository

class App : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.notifier.ensureChannels()
        ru.bothub.fire.notify.AlertScheduler.schedule(this)
        ru.bothub.fire.widget.WidgetUpdater.schedulePeriodic(this)
    }
}

/**
 * Простой контейнер зависимостей: приложение небольшое, DI-фреймворк здесь лишний.
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings = Settings(appContext)

    val database: AppDatabase = Room.databaseBuilder(
        appContext, AppDatabase::class.java, "bothub-fire.db"
    ).fallbackToDestructiveMigration().build()

    val rest = RestClient()
    val mcp = McpClient()
    val liveFeed = LiveFeed(scope)

    val market = MarketRepository(rest, database)
    val alerts = AlertRepository(database)
    val news = NewsRepository(mcp, database, appContext)

    val notifier = ru.bothub.fire.notify.Notifier(appContext)

    val firebase = ru.bothub.fire.auth.FirebaseController(appContext)

    val auth = ru.bothub.fire.auth.AuthManager(appContext)

    val sync = ru.bothub.fire.sync.SyncManager(appContext)

    val offline = ru.bothub.fire.web.OfflineCache(appContext)
}
