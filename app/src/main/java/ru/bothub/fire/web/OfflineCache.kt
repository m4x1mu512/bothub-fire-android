package ru.bothub.fire.web

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.bothub.fire.data.db.SnapshotEntity
import java.io.File
import java.net.URLEncoder

/**
 * Офлайн-кэш страниц.
 *
 * Каждая открытая страница сохраняется целиком (HTML) во внутреннее хранилище
 * приложения, а индекс лежит в Room. Когда сеть недоступна, WebView показывает
 * сохранённую копию последней открытой версии — новости, котировки и разделы
 * остаются читаемыми без интернета.
 *
 * Статику (CSS, JS) WebView кладёт в свой собственный HTTP-кэш, поэтому
 * сохранённая страница в офлайне выглядит почти как живая.
 */
class OfflineCache(private val context: Context) {

    private val dir: File get() = File(context.filesDir, DIR).apply { if (!exists()) mkdirs() }

    fun fileFor(url: String): File = File(dir, fileName(url))

    /** Сохраняет HTML страницы. Возвращает false, если запись не удалась. */
    fun save(url: String, title: String, html: String): Boolean = runCatching {
        val file = fileFor(url)
        file.writeText(html)
        true
    }.getOrDefault(false)

    fun load(url: String): String? = runCatching {
        val file = fileFor(url)
        if (file.exists()) file.readText() else null
    }.getOrNull()

    fun has(url: String): Boolean = fileFor(url).exists()

    suspend fun list(): List<SnapshotEntity> = withContext(Dispatchers.IO) {
        val dao = database().snapshotDao()
        dao.all()
    }

    suspend fun index(url: String, title: String, bytes: Long) = withContext(Dispatchers.IO) {
        database().snapshotDao().upsert(
            SnapshotEntity(
                url = url,
                fileName = fileName(url),
                title = title,
                savedAt = System.currentTimeMillis(),
                bytes = bytes
            )
        )
    }

    suspend fun clear(): Long = withContext(Dispatchers.IO) {
        val bytes = dir.listFiles()?.sumOf { it.length() } ?: 0L
        dir.listFiles()?.forEach { it.delete() }
        database().snapshotDao().clear()
        bytes
    }

    fun totalBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    private fun database() =
        (context.applicationContext as ru.bothub.fire.App).container.database

    companion object {
        private const val DIR = "snapshots"

        fun fileName(url: String): String =
            URLEncoder.encode(url, "UTF-8").replace("%", "_").take(180) + ".html"
    }
}
