package ru.bothub.fire.data.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import ru.bothub.fire.BuildConfig
import ru.bothub.fire.data.model.Candle
import ru.bothub.fire.data.model.CandleSeries
import ru.bothub.fire.data.model.Quote
import ru.bothub.fire.data.model.SearchHit
import ru.bothub.fire.data.model.SymbolInfo
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

/**
 * Клиент внутреннего REST-API сайта (`/api/...`).
 *
 * Форматы ответов:
 *  - `/api/quotes?keys=CRYPTO:BTC,VIZ:GOLD&f=c:fx`
 *      → `{"at":"…","poll":5000,"quotes":{"CRYPTO:BTC":{"at":"…","dir":"up","n":60437.61,"c:fx":"+1,84%"}}}`
 *  - `/api/trading/symbol?ref=CRYPTO:BTC`
 *      → `{"ref":"CRYPTO:BTC","sym":"BTC","q":"market=crypto&symbol=BTC","tfs":[…],"tf":"1d","ccy":"USD",…}`
 *  - `/api/chart/candles?market=crypto&symbol=BTC&tf=1d&n=400&lean=1[&before=…]`
 *      → `{"tf":"1d","total":401,"start":381,"more":true,"candles":[[time,o,h,l,c,v],…]}`
 */
class RestClient(
    private val baseUrl: String = BuildConfig.SITE_URL.trimEnd('/')
) {
    suspend fun quotes(keys: List<String>, lang: String = "ru"): List<Quote> = withContext(Dispatchers.IO) {
        if (keys.isEmpty()) return@withContext emptyList()
        val url = "$baseUrl/api/quotes?keys=${keys.joinToString(",") { enc(it) }}&f=${enc(TOKEN_CHANGE)}&lang=${enc(lang)}"
        val root = getJson(url)
        val quotes = root.optJSONObject("quotes") ?: return@withContext emptyList()
        val out = ArrayList<Quote>(quotes.length())
        quotes.keys().forEach { key ->
            val o = quotes.optJSONObject(key) ?: return@forEach
            out += Quote(
                key = key,
                price = o.optDouble("n", Double.NaN),
                changePct = parsePercent(o.optString("c:$TOKEN_CHANGE")),
                direction = when (o.optString("dir")) {
                    "up" -> 1
                    "down" -> -1
                    else -> 0
                },
                currency = null,
                updatedAt = parseTime(o.optString("at"))
            )
        }
        out
    }

    /** Описание инструмента по его [ref] вида `CRYPTO:BTC` или `VIZ:GOLD`. */
    suspend fun symbol(ref: String): SymbolInfo = withContext(Dispatchers.IO) {
        val o = getJson("$baseUrl/api/trading/symbol?ref=${enc(ref)}")
        val market = o.optString("tag")
        SymbolInfo(
            ref = o.optString("ref", ref),
            symbol = o.optString("sym"),
            name = o.optString("name"),
            label = o.optString("label"),
            market = market,
            query = o.optString("q"),
            timeframes = o.optJSONArray("tfs")?.toStringList() ?: listOf("1d"),
            defaultTimeframe = o.optString("tf", "1d"),
            currency = o.optString("ccy").ifBlank { null },
            tick = o.optDouble("tick", 0.01),
            href = o.optString("href").ifBlank { null }
        )
    }

    /**
     * Свечи. [before] — метка времени самой старой свечи, которую уже есть
     * (для дневных таймфреймов сервер ждёт дату в формате `ГГГГ-ММ-ДД`).
     */
    suspend fun candles(
        info: SymbolInfo,
        timeframe: String,
        limit: Int = 400,
        before: Long? = null
    ): CandleSeries = withContext(Dispatchers.IO) {
        val beforeParam = before?.let {
            if (isDailyTimeframe(timeframe)) dateOf(it) else it.toString()
        }
        val sb = StringBuilder("$baseUrl/api/chart/candles?")
        sb.append(info.query.ifBlank { "symbol=${enc(info.symbol)}" })
        sb.append("&tf=${enc(timeframe)}&n=$limit&lean=1")
        if (beforeParam != null) sb.append("&before=${enc(beforeParam)}")
        val root = getJson(sb.toString())
        val arr = root.optJSONArray("candles") ?: JSONArray()
        val list = ArrayList<Candle>(arr.length())
        for (i in 0 until arr.length()) {
            val row = arr.optJSONArray(i) ?: continue
            val ts = row.opt(0)
            val time = when (ts) {
                is Number -> ts.toLong() * 1000L
                is String -> parseDate(ts)
                else -> 0L
            }
            list += Candle(
                time = time,
                open = row.optDouble(1, 0.0),
                high = row.optDouble(2, 0.0),
                low = row.optDouble(3, 0.0),
                close = row.optDouble(4, 0.0),
                volume = row.optDouble(5, 0.0)
            )
        }
        CandleSeries(
            symbolKey = info.quoteKey,
            timeframe = timeframe,
            candles = list.sortedBy { it.time },
            hasMore = root.optBoolean("more")
        )
    }

    suspend fun search(query: String, lang: String = "ru"): List<SearchHit> = withContext(Dispatchers.IO) {
        val arr = getJsonArray("$baseUrl/api/search?q=${enc(query)}&lang=${enc(lang)}")
        val out = ArrayList<SearchHit>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out += SearchHit(
                type = o.optString("type"),
                symbol = o.optString("symbol"),
                name = o.optString("name"),
                typeLabel = o.optString("typeLabel"),
                href = o.optString("href").ifBlank { null }
            )
        }
        out
    }

    // ---- низкоуровневые помощники -------------------------------------------------

    private fun getJson(url: String): JSONObject {
        val body = Http.client.newCall(Http.get(url)).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} для $url")
            resp.body?.string().orEmpty()
        }
        return JSONObject(body)
    }

    private fun getJsonArray(url: String): JSONArray {
        val body = Http.client.newCall(Http.get(url)).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} для $url")
            resp.body?.string().orEmpty()
        }
        return JSONArray(body)
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        /** Токен формата «изменение в процентах» — на языке сайта это `c:fx`. */
        const val TOKEN_CHANGE = "fx"
    }
}

/** Дневные и более крупные таймфреймы датируются строками, а не epoch-секундами. */
internal fun isDailyTimeframe(tf: String): Boolean =
    tf == "1d" || tf == "1w" || tf == "1mo"

/** «2026-11-10» → epoch millis полуночи UTC. */
internal fun parseDate(value: String): Long = runCatching {
    val parts = value.split("-").mapNotNull { it.toIntOrNull() }
    if (parts.size < 3) 0L
    else java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(parts[0], parts[1] - 1, parts[2], 0, 0, 0)
    }.timeInMillis
}.getOrDefault(0L)

/** Epoch millis → «2026-11-10». */
internal fun dateOf(millis: Long): String {
    val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
    cal.timeInMillis = millis
    return String.format(
        Locale.US, "%04d-%02d-%02d",
        cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1,
        cal.get(java.util.Calendar.DAY_OF_MONTH)
    )
}

/** ISO-время ответа API → epoch millis. */
internal fun parseTime(value: String): Long = runCatching {
    val formats = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd HH:mm:ss"
    )
    for (f in formats) {
        try {
            val sdf = java.text.SimpleDateFormat(f, Locale.US)
            sdf.timeZone = java.util.TimeZone.getTimeZone("UTC")
            return sdf.parse(value)?.time ?: continue
        } catch (_: Exception) {
        }
    }
    0L
}.getOrDefault(0L)

/**
 * Разбирает процент из строки вида «+1,84%» (ru) или «+1.84%» (en).
 * Знак «−» (U+2212) и «-» оба трактуются как минус.
 */
internal fun parsePercent(value: String): Double? {
    if (value.isBlank()) return null
    val minus = value.contains('−') || value.contains('-')
    val digits = value.replace(',', '.').replace("−", "").replace("-", "")
        .filter { it.isDigit() || it == '.' }
    val d = digits.toDoubleOrNull() ?: return null
    return if (minus) -d else d
}

private fun JSONArray.toStringList(): List<String> =
    (0 until length()).mapNotNull { optString(it).ifBlank { null } }
