package ru.bothub.fire.data.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import ru.bothub.fire.BuildConfig
import ru.bothub.fire.data.model.Quote
import java.util.concurrent.atomic.AtomicInteger

/** Обновление котировки, пришедшее по живому фиду. */
data class QuoteTick(
    val quote: Quote,
    val marketCap: Double? = null,
    val priceInRub: Double? = null
)

/**
 * Живая лента котировок: WebSocket `wss://<site>/ws`.
 *
 * Протокол:
 *  - при соединении шлём `{"t":"sub","keys":["CRYPTO:BTC"],"f":["c:fx","c:usd","m","rb"],"news":null,"nv":""}`;
 *  - сервер присылает `{"t":"q","ts":…,"quotes":{…}}` — по ключу `РЫНОК:ИНСТРУМЕНТ`;
 *  - на `{"t":"hb"}` отвечаем `{"t":"pong"}`, иначе соединение закрывается.
 *
 * Класс сам переподключается с растущей паузой и умеет менять список ключей
 * на лету (подписка уходит тем же сокетом).
 */
class LiveFeed(
    private val scope: CoroutineScope,
    private val baseUrl: String = BuildConfig.SITE_URL
) {
    // Буфер шире прежнего: на активных инструментах подписчик (график на
    // главном потоке) не должен терять тики из-за кратковременного отставания.
    private val _ticks = MutableSharedFlow<QuoteTick>(replay = 0, extraBufferCapacity = 512)
    val ticks: SharedFlow<QuoteTick> = _ticks

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    /**
     * Подписки разных владельцев складываются: фоновый монитор и открытый
     * экран графиков могут смотреть разные инструменты одновременно.
     */
    private val owners = LinkedHashMap<String, List<String>>()

    private val _keys = MutableStateFlow<List<String>>(emptyList())
    val keys: StateFlow<List<String>> = _keys

    private var socket: WebSocket? = null
    private var retryJob: Job? = null
    private val tries = AtomicInteger(0)
    private var lastMessageAt = 0L

    /** Подписаться на набор инструментов от имени владельца [owner]. */
    fun subscribe(owner: String, keys: List<String>) {
        owners[owner] = keys.distinct()
        _keys.value = owners.values.flatten().distinct()
        if (socket == null) connect() else sendSubscription()
    }

    /** Снять подписку владельца. */
    fun unsubscribe(owner: String) {
        owners.remove(owner)
        _keys.value = owners.values.flatten().distinct()
        if (_keys.value.isEmpty()) {
            disconnect()
        } else {
            sendSubscription()
        }
    }

    fun disconnect() {
        retryJob?.cancel()
        retryJob = null
        socket?.close(1000, "bye")
        socket = null
        _connected.value = false
        owners.clear()
        _keys.value = emptyList()
    }

    private fun connect() {
        val scheme = if (baseUrl.startsWith("https")) "wss" else "ws"
        val host = baseUrl.removePrefix("https://").removePrefix("http://").trimEnd('/')
        val url = "$scheme://$host/ws?lang=ru"
        val request = Request.Builder().url(url).build()
        socket = Http.client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                tries.set(0)
                _connected.value = true
                lastMessageAt = System.currentTimeMillis()
                sendSubscription()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                lastMessageAt = System.currentTimeMillis()
                val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (msg.optString("t")) {
                    "hb" -> webSocket.send("{\"t\":\"pong\"}")
                    "q" -> handleQuotes(msg)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                _connected.value = false
                socket = null
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                _connected.value = false
                socket = null
                if (code != 1000) scheduleReconnect()
            }
        })
    }

    private fun sendSubscription() {
        val ws = socket ?: return
        val keys = _keys.value
        if (keys.isEmpty()) return
        val payload = JSONObject().apply {
            put("t", "sub")
            put("keys", org.json.JSONArray(keys))
            put("f", org.json.JSONArray(listOf("c:fx", "c:usd", "m", "rb")))
            put("news", JSONObject.NULL)
            put("nv", "")
        }.toString()
        ws.send(payload)
    }

    private fun handleQuotes(msg: JSONObject) {
        val quotes = msg.optJSONObject("quotes") ?: return
        // Время самого сообщения — запасной источник, если у отдельной
        // котировки нет разборчивого `at`: по нему график определяет,
        // какому бару принадлежит тик.
        val messageAt = normalizeEpochMillis(msg.optLong("ts", 0L))
        quotes.keys().forEach { key ->
            val o = quotes.optJSONObject(key) ?: return@forEach
            val price = o.optDouble("n", Double.NaN)
            if (price.isNaN()) return@forEach
            val change = parsePercent(o.optString("c:fx")) ?: parsePercent(o.optString("c:usd"))
            val atRaw = o.opt("at")
            val quoteAt = when (atRaw) {
                is Number -> normalizeEpochMillis(atRaw.toLong())
                else -> parseTime(o.optString("at"))
            }.takeIf { it > 0L } ?: messageAt
            val quote = Quote(
                key = key,
                price = price,
                changePct = change,
                direction = when (o.optString("dir")) {
                    "up" -> 1
                    "down" -> -1
                    else -> 0
                },
                currency = null,
                updatedAt = quoteAt
            )
            val tick = QuoteTick(
                quote = quote,
                marketCap = o.optString("m").takeIf { it.isNotBlank() }?.let { parseMoney(it) },
                priceInRub = o.optString("rb").takeIf { it.isNotBlank() }?.let { parseMoney(it) }
            )
            _ticks.tryEmit(tick)
        }
    }

    private fun scheduleReconnect() {
        if (retryJob?.isActive == true) return
        retryJob = scope.launch {
            val base = minOf(60_000L, 1000L * (1L shl tries.getAndIncrement().coerceAtMost(6)))
            delay(base + (0..500L).random())
            if (_keys.value.isNotEmpty()) connect()
        }
    }

    /** Сокет молчит дольше двух минут — считаем его умершим и переподключаемся. */
    fun isStale(): Boolean =
        socket != null && _connected.value && System.currentTimeMillis() - lastMessageAt > 120_000

    companion object {
        /** «$60 471» / «5 271 828 ₽» → число. */
        fun parseMoney(text: String): Double? {
            val cleaned = text.replace(" ", "").replace(" ", "")
                .replace("$", "").replace("€", "").replace("£", "")
                .replace("₽", "").replace("%", "")
            val digits = cleaned.filter { it.isDigit() || it == '.' || it == '-' }
            return digits.toDoubleOrNull()
        }

        /** Секунды или миллисекунды эпохи → миллисекунды; неположительные значения остаются нулём. */
        fun normalizeEpochMillis(value: Long): Long = when {
            value <= 0L -> 0L
            value < 100_000_000_000L -> value * 1_000L
            else -> value
        }
    }
}
