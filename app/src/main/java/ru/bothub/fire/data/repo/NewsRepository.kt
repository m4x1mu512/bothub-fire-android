package ru.bothub.fire.data.repo

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.bothub.fire.data.db.AppDatabase
import ru.bothub.fire.data.db.NewsEntity
import ru.bothub.fire.data.model.NewsStory
import ru.bothub.fire.data.net.McpClient

/**
 * Новости с оценкой важности — источник уведомлений «о важных изменениях на рынке».
 *
 * Данные берутся из публичного MCP-интерфейса сайта (read-only, без ключей).
 * Важность 2..5: пользователь выбирает порог, выше которого приходят push.
 */
class NewsRepository(
    private val mcp: McpClient,
    private val db: AppDatabase,
    context: Context
) {
    private val prefs = context.applicationContext.getSharedPreferences("fire_news", Context.MODE_PRIVATE)

    suspend fun fetch(minImportance: Int = 4, region: String? = null, topic: String? = null):
        List<NewsStory> = withContext(Dispatchers.IO) {
        val stories = runCatching { mcp.news(minImportance, region, topic) }.getOrDefault(emptyList())
        if (stories.isNotEmpty()) {
            db.newsDao().upsert(stories.map {
                NewsEntity(
                    id = it.id, title = it.title, summary = it.summary, importance = it.importance,
                    topic = it.topic, region = it.region, tickers = it.tickers.joinToString(","),
                    url = it.url, firstAt = it.firstAt
                )
            })
        }
        stories
    }

    suspend fun cached(): List<NewsStory> = withContext(Dispatchers.IO) {
        db.newsDao().recent().map {
            NewsStory(
                id = it.id, title = it.title, summary = it.summary, importance = it.importance,
                topic = it.topic, region = it.region,
                tickers = it.tickers.split(",").filter { s -> s.isNotBlank() },
                url = it.url, firstAt = it.firstAt
            )
        }
    }

    /** Новость уже показывали — повторно не оповещаем. */
    fun isSeen(id: Long): Boolean = seenIds().contains(id.toString())

    fun markSeen(ids: List<Long>) {
        if (ids.isEmpty()) return
        val current = seenIds().toMutableSet()
        current.addAll(ids.map { it.toString() })
        // храним не больше 500 id, иначе pref-файл разрастается
        val trimmed = current.toList().takeLast(500).toSet()
        prefs.edit { putStringSet(KEY_SEEN, trimmed) }
    }

    private fun seenIds(): Set<String> =
        prefs.getStringSet(KEY_SEEN, emptySet()).orEmpty()

    fun clearSeen() = prefs.edit { remove(KEY_SEEN) }

    companion object {
        private const val KEY_SEEN = "seen_ids"
    }
}
