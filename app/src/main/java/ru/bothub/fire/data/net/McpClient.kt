package ru.bothub.fire.data.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ru.bothub.fire.BuildConfig
import ru.bothub.fire.data.model.NewsStory
import ru.bothub.fire.data.model.Quote
import ru.bothub.fire.data.model.SearchHit
import java.io.IOException

/**
 * Клиент MCP-сервера BotHub FiRe (`https://fire.bothub.chat/mcp`).
 *
 * Это тот же публичный интерфейс, который сервер показывает ИИ-помощникам:
 * read-only, без ключей, лимит 60 запросов в минуту. Через него приложение
 * получает новости с оценкой важности (2..5) — по ним строятся push-уведомления
 * о важных изменениях на рынке.
 *
 * Формат ответа: JSON-RPC 2.0. Полезная нагрузка лежит в
 * `result.structuredContent` (объект) либо в `result.content[0].text` (строка JSON).
 */
class McpClient(
    private val endpoint: String = BuildConfig.MCP_URL
) {
    private var nextId = 1L
    @Volatile private var initialized = false

    suspend fun news(
        minImportance: Int = 4,
        region: String? = null,
        topic: String? = null,
        ticker: String? = null,
        lang: String = "ru"
    ): List<NewsStory> = withContext(Dispatchers.IO) {
        val args = JSONObject().apply {
            put("minImportance", minImportance)
            put("lang", lang)
            region?.let { put("region", it) }
            topic?.let { put("topic", it) }
            ticker?.let { put("ticker", it) }
        }
        val res = call("news", args)
        val stories = res.optJSONArray("stories") ?: JSONArray()
        val out = ArrayList<NewsStory>(stories.length())
        for (i in 0 until stories.length()) {
            val o = stories.optJSONObject(i) ?: continue
            out += NewsStory(
                id = o.optLong("id", 0L),
                title = o.optString("title"),
                summary = o.optString("summary"),
                importance = o.optInt("importance", 3),
                topic = o.optString("topic"),
                region = o.optString("region"),
                tickers = o.optJSONArray("tickers")?.toStringList().orEmpty(),
                url = o.optString("url").ifBlank { null },
                firstAt = parseTime(o.optString("firstAt"))
            )
        }
        out
    }

    suspend fun quote(symbol: String, market: String? = null, lang: String = "ru"): Quote? =
        withContext(Dispatchers.IO) {
            val args = JSONObject().apply {
                put("symbol", symbol)
                put("lang", lang)
                market?.let { put("market", it) }
            }
            val res = call("quote", args)
            if (res.optDouble("price", Double.NaN).isNaN()) return@withContext null
            val key = market?.let { "$it:$symbol" }
                ?: res.optString("market").let { m -> if (m.isBlank()) symbol else "$m:$symbol" }
            Quote(
                key = key,
                price = res.optDouble("price", 0.0),
                changePct = if (res.has("changePct")) res.optDouble("changePct") else null,
                direction = when {
                    res.optDouble("changePct", 0.0) > 0 -> 1
                    res.optDouble("changePct", 0.0) < 0 -> -1
                    else -> 0
                },
                currency = res.optString("currency").ifBlank { null },
                updatedAt = parseTime(res.optString("at"))
            )
        }

    suspend fun search(query: String, lang: String = "ru"): List<SearchHit> = withContext(Dispatchers.IO) {
        val args = JSONObject().apply {
            put("query", query)
            put("lang", lang)
        }
        val res = call("search", args)
        val items = res.optJSONArray("items") ?: res.optJSONArray("results") ?: JSONArray()
        val out = ArrayList<SearchHit>(items.length())
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            out += SearchHit(
                type = o.optString("type", o.optString("market")),
                symbol = o.optString("symbol"),
                name = o.optString("name"),
                typeLabel = o.optString("typeLabel"),
                href = o.optString("url").ifBlank { null }
            )
        }
        out
    }

    /** Произвольный вызов инструмента MCP — используется для глубокой аналитики. */
    suspend fun call(tool: String, args: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        ensureInitialized()
        val body = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", nextId++)
            put("method", "tools/call")
            put("params", JSONObject().apply {
                put("name", tool)
                put("arguments", args)
            })
        }.toString()
        val raw = Http.client.newCall(
            Http.postJson(endpoint, body, mapOf("Accept" to "application/json, text/event-stream"))
        ).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("MCP HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val rpc = JSONObject(parseSse(raw))
        val error = rpc.optJSONObject("error")
        if (error != null) throw IOException("MCP: ${error.optString("message")}")
        val result = rpc.optJSONObject("result") ?: throw IOException("MCP: пустой результат")
        result.optJSONObject("structuredContent")
            ?: result.optJSONArray("content")?.optJSONObject(0)?.optString("text")
                ?.let { JSONObject(it) }
            ?: JSONObject()
    }

    private suspend fun ensureInitialized() {
        if (initialized) return
        val body = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", nextId++)
            put("method", "initialize")
            put("params", JSONObject().apply {
                put("protocolVersion", "2024-11-05")
                put("capabilities", JSONObject())
                put("clientInfo", JSONObject().apply {
                    put("name", "bothub-fire-android")
                    put("version", BuildConfig.VERSION_NAME)
                })
            })
        }.toString()
        runCatching {
            Http.client.newCall(
                Http.postJson(endpoint, body, mapOf("Accept" to "application/json, text/event-stream"))
            ).execute().use { it.body?.string() }
        }
        initialized = true
    }

    /** Сервер умеет отдавать поток SSE — вытаскиваем из него последний JSON-объект. */
    private fun parseSse(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("event:") && !trimmed.startsWith("data:")) return trimmed
        val chunk = trimmed.lines()
            .filter { it.startsWith("data:") }
            .map { it.removePrefix("data:").trim() }
            .lastOrNull { it.isNotBlank() }
        return chunk ?: trimmed
    }
}

private fun JSONArray.toStringList(): List<String> =
    (0 until length()).mapNotNull { optString(it).ifBlank { null } }
