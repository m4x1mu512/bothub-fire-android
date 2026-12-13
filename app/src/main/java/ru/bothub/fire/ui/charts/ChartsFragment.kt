package ru.bothub.fire.ui.charts

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.content.ContextCompat
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.bothub.fire.App
import ru.bothub.fire.R
import ru.bothub.fire.data.model.Candle
import ru.bothub.fire.data.model.Quote
import ru.bothub.fire.data.model.SearchHit
import ru.bothub.fire.data.model.SymbolInfo
import ru.bothub.fire.data.prefs.Settings
import ru.bothub.fire.databinding.FragmentChartsBinding
import ru.bothub.fire.export.ExportActions
import ru.bothub.fire.notify.Notifier
import ru.bothub.fire.ui.alerts.AlertDialogs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Экран графиков в духе TradingView: поиск, быстрый ряд тикеров, шапка
 * с живой ценой и временем обновления, человеческие таймфреймы, типы
 * графика (свечи/линия/область), индикаторы MA20·50 и объём, перекрестие
 * с OHLC-легендой.
 *
 * Обновление — по модели TradingView: история свечей грузится один раз
 * (`/api/chart/candles`), дальше каждый тик WebSocket-фида формирует
 * текущий бар (см. [RealtimeBars]): внутри интервала обновляются
 * close/high/low, на границе интервала открывается новая свеча. Точность
 * объёма и экстремумов между снимками котировок доводит периодическая
 * REST-сверка хвоста ряда — быстрее и точнее, чем ждать ручного обновления.
 */
class ChartsFragment : Fragment(R.layout.fragment_charts) {

    private var _binding: FragmentChartsBinding? = null
    private val binding get() = _binding!!

    private var searchJob: Job? = null
    private var liveJob: Job? = null
    private var connectionJob: Job? = null
    private var candleJob: Job? = null
    private var loadJob: Job? = null
    private var reconcileJob: Job? = null
    private var rolloverJob: Job? = null
    private var info: SymbolInfo? = null
    private var liveQuote: Quote? = null
    private var candles: List<Candle> = emptyList()
    private var selectedCandle: Candle? = null
    private var lastTickAtMillis: Long = 0L
    private var isInWatchlist: Boolean = false

    /** Инструмент/таймфрейм, к которым относится текущий ряд и живой фид. */
    private var activeSymbolKey: String? = null
    private var activeTimeframe: String? = null
    private var lastReconcileAtMillis: Long = 0L
    private var lastRolledBarTime: Long = 0L
    private var wasConnected: Boolean = false

    private val clockFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val candleTimeFormat = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())

    private val adapter = SearchAdapter { hit -> onSearchResult(hit) }

    private fun container() = (requireActivity().application as App).container

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentChartsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.searchResults.layoutManager = LinearLayoutManager(requireContext())
        binding.searchResults.adapter = adapter

        binding.search.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val query = binding.search.text?.toString().orEmpty()
                lifecycleScope.launch { performSearch(query) }
                true
            } else {
                false
            }
        }
        binding.search.addTextChangedListener(
            afterTextChanged = { text ->
                val query = text?.toString().orEmpty()
                if (query.length < 2) {
                    binding.searchResults.visibility = View.GONE
                    return@addTextChangedListener
                }
                searchJob?.cancel()
                searchJob = lifecycleScope.launch {
                    delay(350)
                    performSearch(query)
                }
            }
        )

        binding.btnWatchlist.setOnClickListener { addToWatchlist() }
        binding.btnAlert.setOnClickListener { createAlert() }
        binding.btnExport.setOnClickListener { exportData() }
        binding.btnRefresh.setOnClickListener { info?.let { loadCandles(it) } }

        // Тап или перекрестие (долгое нажатие) — OHLC-легенда свечи под пальцем.
        binding.chart.setOnChartTapListener { candle ->
            candle?.let { showOhlc(it) }
        }

        buildTimeframeChips()
        setupChartControls()
        applyChartSettingsFromPrefs()
        populateQuickSymbols()

        val saved = savedInstanceState?.getString(STATE_SYMBOL)
        val initial = saved
            ?: container().settings.lastSymbolKey.takeIf { it.isNotBlank() }
            ?: DEFAULT_SYMBOL
        showSymbol(initial)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        info?.let { outState.putString(STATE_SYMBOL, it.quoteKey) }
    }

    override fun onDestroyView() {
        searchJob?.cancel()
        liveJob?.cancel()
        connectionJob?.cancel()
        candleJob?.cancel()
        loadJob?.cancel()
        reconcileJob?.cancel()
        rolloverJob?.cancel()
        _binding = null
        runCatching { container().liveFeed.unsubscribe(OWNER_CHARTS) }
        super.onDestroyView()
    }

    // ---- открытие инструмента ----------------------------------------------------------

    /** Открывает инструмент по ключу `РЫНОК:ИНСТРУМЕНТ`. */
    fun showSymbol(symbolKey: String) {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            setLoading(true)
            val loaded = runCatching { container().market.symbol(symbolKey) }.getOrNull()
            if (!isAdded) return@launch
            if (loaded == null) {
                setLoading(false)
                binding.emptyState.visibility = View.VISIBLE
                showMessage(getString(R.string.charts_load_error), retry = { showSymbol(symbolKey) })
                return@launch
            }
            info = loaded
            liveQuote = null
            lastTickAtMillis = 0L
            selectedCandle = null
            container().settings.lastSymbolKey = loaded.quoteKey

            val view = _binding ?: return@launch
            view.symbolTitle.text = loaded.label.ifBlank { loaded.name }.ifBlank { loaded.symbol }
            view.symbolTitle.visibility = View.VISIBLE
            view.symbolPrice.visibility = View.GONE
            view.ohlcLegend.visibility = View.GONE
            view.emptyState.visibility = View.GONE
            buildTimeframeChips(loaded)

            // Кэшированная котировка — цена видна сразу, пока живой фид не прислал первый тик.
            val cached = runCatching { container().market.cachedQuotes(listOf(loaded.quoteKey)) }
                .getOrDefault(emptyList())
                .firstOrNull()
            if (cached != null && isAdded && info?.quoteKey == loaded.quoteKey) {
                liveQuote = cached
                updatePriceUI(cached)
            }
            refreshWatchlistState(loaded)
            loadCandles(loaded)
        }
    }

    // ---- поиск -------------------------------------------------------------------------

    private suspend fun performSearch(query: String) {
        val hits = container().market.search(query)
        if (!isAdded) return
        adapter.submit(hits)
        binding.searchResults.visibility = if (hits.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun onSearchResult(hit: SearchHit) {
        binding.searchResults.visibility = View.GONE
        binding.search.setText(hit.symbol)
        binding.search.setSelection(hit.symbol.length)
        showSymbol(refFor(hit))
    }

    /**
     * Ключ инструмента: для акций и монет — «РЫНОК:ТИКЕР», для графиков
     * (нефть, золото, ставки) — слаг из адреса страницы, например `gold`.
     */
    private fun refFor(hit: SearchHit): String {
        if (hit.type.equals("VIZ", ignoreCase = true)) {
            val slug = hit.href?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            if (slug != null) return slug
        }
        return if (hit.type.isBlank()) hit.symbol else "${hit.type.uppercase()}:${hit.symbol}"
    }

    // ---- быстрый ряд тикеров (watchlist + популярные) ---------------------------------

    private fun populateQuickSymbols() {
        lifecycleScope.launch {
            val watchlist = runCatching { container().market.watchlist() }.getOrDefault(emptyList())
            if (!isAdded) return@launch
            val view = _binding ?: return@launch
            view.quickSymbols.removeAllViews()
            val seen = mutableSetOf<String>()

            fun addChip(key: String, label: String) {
                if (!seen.add(key)) return
                val chip = Chip(requireContext()).apply {
                    text = label
                    tag = key
                    isCheckable = false
                    setOnClickListener { showSymbol(key) }
                }
                view.quickSymbols.addView(chip)
            }

            watchlist.forEach { item ->
                val short = item.symbolKey.substringAfter(':').ifBlank { item.symbolName }
                addChip(item.symbolKey, short)
            }
            DEFAULT_QUICK_SYMBOLS.forEach { (key, label) -> addChip(key, label) }
        }
    }

    // ---- таймфреймы ---------------------------------------------------------------------

    private fun buildTimeframeChips(symbol: SymbolInfo? = null) {
        val frames = symbol?.timeframes?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_TIMEFRAMES
        val remembered = container().settings.lastTimeframe
        val defaultTf = symbol?.defaultTimeframe
        val preferred = when {
            remembered in frames -> remembered
            defaultTf != null && defaultTf in frames -> defaultTf!!
            "1d" in frames -> "1d"
            else -> frames.first()
        }
        binding.timeframes.removeAllViews()
        frames.forEach { tf ->
            val chip = Chip(requireContext()).apply {
                id = View.generateViewId()
                text = timeframeLabel(tf)
                contentDescription = tf
                isCheckable = true
                isChecked = tf == preferred
                tag = tf
                setOnClickListener {
                    container().settings.lastTimeframe = tf
                    symbol?.let { loadCandles(it, tf) }
                }
            }
            binding.timeframes.addView(chip)
        }
    }

    private fun selectedTimeframe(): String {
        val fallback = container().settings.lastTimeframe
        val checkedId = binding.timeframes.checkedChipId
        if (checkedId == View.NO_ID) return fallback
        val chip = binding.timeframes.findViewById<Chip>(checkedId) ?: return fallback
        return (chip.tag as? String) ?: fallback
    }

    private fun timeframeLabel(tf: String): String = TIMEFRAME_LABELS[tf] ?: tf

    // ---- тип графика и индикаторы --------------------------------------------------------

    private fun setupChartControls() {
        binding.chipTypeCandles.setOnClickListener { applyChartType(Settings.CHART_CANDLES) }
        binding.chipTypeLine.setOnClickListener { applyChartType(Settings.CHART_LINE) }
        binding.chipTypeArea.setOnClickListener { applyChartType(Settings.CHART_AREA) }
        // У Material Chip две перегрузки setOnCheckedChangeListener, поэтому тогглы ведём
        // через обычный клик: к моменту слушателя чипы уже переключили своё isChecked.
        binding.chipMa.setOnClickListener {
            val isChecked = binding.chipMa.isChecked
            container().settings.showMovingAverages = isChecked
            binding.chart.setShowMovingAverages(isChecked)
        }
        binding.chipVolume.setOnClickListener {
            val isChecked = binding.chipVolume.isChecked
            container().settings.showVolume = isChecked
            binding.chart.setShowVolume(isChecked)
        }
    }

    private fun applyChartType(type: String) {
        container().settings.chartType = type
        binding.chipTypeCandles.isChecked = type == Settings.CHART_CANDLES
        binding.chipTypeLine.isChecked = type == Settings.CHART_LINE
        binding.chipTypeArea.isChecked = type == Settings.CHART_AREA
        binding.chart.setChartType(
            when (type) {
                Settings.CHART_LINE -> ChartRenderer.CHART_LINE
                Settings.CHART_AREA -> ChartRenderer.CHART_AREA
                else -> ChartRenderer.CHART_CANDLES
            }
        )
    }

    private fun applyChartSettingsFromPrefs() {
        val view = _binding ?: return
        val settings = container().settings
        view.chipTypeCandles.isChecked = settings.chartType == Settings.CHART_CANDLES
        view.chipTypeLine.isChecked = settings.chartType == Settings.CHART_LINE
        view.chipTypeArea.isChecked = settings.chartType == Settings.CHART_AREA
        view.chipMa.isChecked = settings.showMovingAverages
        view.chipVolume.isChecked = settings.showVolume
        view.chart.setChartType(
            when (settings.chartType) {
                Settings.CHART_LINE -> ChartRenderer.CHART_LINE
                Settings.CHART_AREA -> ChartRenderer.CHART_AREA
                else -> ChartRenderer.CHART_CANDLES
            }
        )
        view.chart.setShowMovingAverages(settings.showMovingAverages)
        view.chart.setShowVolume(settings.showVolume)
        view.chart.setDark(isDarkTheme())
    }

    // ---- загрузка свечей и живой фид -----------------------------------------------------

    private fun loadCandles(symbol: SymbolInfo?, timeframe: String? = null) {
        val target = symbol ?: return
        val tf = timeframe ?: selectedTimeframe()
        candleJob?.cancel()
        candleJob = lifecycleScope.launch {
            setLoading(true)
            val series = runCatching { container().market.candles(target, tf) }.getOrNull()
            if (!isAdded) return@launch
            setLoading(false)
            // Пока грузились, пользователь уже открыл другой инструмент — не перекрываем его график.
            if (info?.quoteKey != target.quoteKey) return@launch
            if (series == null || series.candles.isEmpty()) {
                showMessage(getString(R.string.charts_load_error), retry = { loadCandles(target, tf) })
                return@launch
            }
            candles = series.candles
            activeSymbolKey = target.quoteKey
            activeTimeframe = tf
            lastReconcileAtMillis = System.currentTimeMillis()
            val view = _binding ?: return@launch
            applyChartSettingsFromPrefs()
            view.chart.setData(candles, liveQuote?.takeIf { it.key == target.quoteKey }?.price)
            view.chart.resetWindow()
            view.chart.setDark(isDarkTheme())
            candles.lastOrNull()?.let { last ->
                selectedCandle = last
                showOhlc(last)
            }
            view.status.text = getString(R.string.charts_status_count, candles.size, tf)
            view.emptyState.visibility = View.GONE
            subscribeLive(target.quoteKey)
        }
    }

    private fun subscribeLive(symbolKey: String) {
        val container = container()
        val timeframe = activeTimeframe ?: selectedTimeframe()
        wasConnected = false
        container.liveFeed.subscribe(OWNER_CHARTS, listOf(symbolKey))
        updateFreshnessUI(container.liveFeed.connected.value, lastTickAtMillis)

        liveJob?.cancel()
        liveJob = lifecycleScope.launch {
            container.liveFeed.ticks.collect { tick ->
                if (tick.quote.key != symbolKey || !isAdded) return@collect
                liveQuote = tick.quote
                val tickTime = tick.quote.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                lastTickAtMillis = tickTime
                _binding ?: return@collect

                // Тик формирует текущий бар, как в TradingView: внутри
                // интервала — обновляем последнюю свечу, на границе — ролловер.
                val result = RealtimeBars.applyTick(candles, timeframe, tickTime, tick.quote.price)
                if (result.changed) {
                    candles = result.candles
                    result.currentBar?.let { bar ->
                        val followedTime = if (result.rolledOver) result.previousBarTime else bar.time
                        if (selectedCandle?.time == followedTime) {
                            showOhlc(bar)
                        }
                        if (result.rolledOver && lastRolledBarTime != bar.time) {
                            lastRolledBarTime = bar.time
                            scheduleRolloverReconcile(symbolKey, timeframe)
                        }
                    }
                }

                binding.chart.setData(candles, tick.quote.price)
                updatePriceUI(tick.quote)
                updateFreshnessUI(true, lastTickAtMillis)
            }
        }

        connectionJob?.cancel()
        connectionJob = lifecycleScope.launch {
            container.liveFeed.connected.collect { isConnected ->
                if (!isAdded) return@collect
                // Соединение вернулось после того, как тики уже шли: за время
                // обрыва текущий бар мог отстать — сверяемся с сервером.
                if (isConnected && !wasConnected && lastTickAtMillis > 0L) {
                    runCatching { refreshLatestCandles(symbolKey, timeframe) }
                }
                wasConnected = isConnected
                updateFreshnessUI(isConnected, lastTickAtMillis)
            }
        }

        startRealtimeReconciliation(symbolKey, timeframe)
    }

    // ---- REST-сверка живости ряда ---------------------------------------------------------

    /**
     * Периодическая сверка хвоста ряда с сервером. Тики дают мгновенную
     * цену, но фид котировок не отдаёт объём сделок и может пропускать
     * экстремумы между снимками — серверные свечи эту часть чинят.
     * Интервал — шестая часть таймфрейма (10..60 с), запрос лёгкий (12 свечей).
     */
    private fun startRealtimeReconciliation(symbolKey: String, timeframe: String) {
        reconcileJob?.cancel()
        reconcileJob = lifecycleScope.launch {
            while (isAdded && info?.quoteKey == symbolKey && activeTimeframe == timeframe) {
                delay(RealtimeBars.reconcileIntervalMs(timeframe))
                if (!isAdded || info?.quoteKey != symbolKey || activeTimeframe != timeframe) break
                refreshLatestCandles(symbolKey, timeframe)
            }
        }
    }

    /** После ролловера серверу нужно дать секунду-две, чтобы новый бар появился в REST. */
    private fun scheduleRolloverReconcile(symbolKey: String, timeframe: String) {
        rolloverJob?.cancel()
        rolloverJob = lifecycleScope.launch {
            delay(ROLLOVER_RECONCILE_DELAY_MS)
            if (isAdded && info?.quoteKey == symbolKey && activeTimeframe == timeframe) {
                refreshLatestCandles(symbolKey, timeframe)
            }
        }
    }

    private suspend fun refreshLatestCandles(symbolKey: String, timeframe: String) {
        val target = info?.takeIf { it.quoteKey == symbolKey } ?: return
        if (activeTimeframe != timeframe) return
        val series = runCatching {
            container().market.candles(target, timeframe, limit = RECONCILE_TAIL_LIMIT)
        }.getOrNull() ?: return
        if (!isAdded || info?.quoteKey != symbolKey || activeTimeframe != timeframe) return
        if (series.candles.isEmpty()) return
        // Больше хвоста вернул только офлайн-фолбэк репозитория (весь кэш):
        // подменять им живой ряд нельзя — он откатит уже сформированные тиками бары.
        if (series.candles.size > RECONCILE_TAIL_LIMIT) return

        var merged = RealtimeBars.mergeAuthoritative(candles, series.candles, maxCandles = MAX_CANDLES)
        // Тик мог прийти, пока шёл запрос: новейшую цену применяем поверх
        // уже авторитетного ряда, чтобы сверка не откатывала график назад.
        val latestLive = liveQuote?.takeIf { it.key == symbolKey }
        if (latestLive != null) {
            val tickTime = latestLive.updatedAt.takeIf { it > 0L } ?: lastTickAtMillis
            if (tickTime > 0L) {
                merged = RealtimeBars.applyTick(merged, timeframe, tickTime, latestLive.price).candles
            }
        }
        candles = merged
        lastReconcileAtMillis = System.currentTimeMillis()
        _binding ?: return
        binding.chart.setData(candles, latestLive?.price)
        binding.status.text = getString(R.string.charts_status_count, candles.size, timeframe)
        // Легенда следует за последним баром, только если выбрана именно она.
        val selectedTime = selectedCandle?.time
        if (selectedTime != null && selectedTime == merged.lastOrNull()?.time) {
            merged.lastOrNull()?.let { showOhlc(it) }
        }
    }

    // ---- шапка: цена, свежесть данных, OHLC ----------------------------------------------

    private fun updatePriceUI(quote: Quote) {
        val view = _binding ?: return
        if (!isAdded) return
        view.symbolPrice.text = formatQuote(quote)
        view.symbolPrice.visibility = View.VISIBLE
        val colorRes = when {
            quote.isUp -> R.color.tv_up
            quote.isDown -> R.color.tv_down
            else -> R.color.tv_flat
        }
        view.symbolPrice.setTextColor(ContextCompat.getColor(requireContext(), colorRes))
    }

    /** Честный статус источника: соединение + время последнего тика, а не вечное «в реальном времени». */
    private fun updateFreshnessUI(connected: Boolean, tickAtMillis: Long) {
        val view = _binding ?: return
        if (!isAdded) return
        val live = connected && tickAtMillis > 0L
        view.freshness.text = when {
            info == null -> getString(R.string.charts_connecting)
            live -> getString(R.string.charts_live_fresh, clockFormat.format(Date(tickAtMillis)))
            connected -> getString(R.string.charts_connecting)
            else -> getString(R.string.charts_disconnected)
        }
        view.freshness.setTextColor(
            ContextCompat.getColor(requireContext(), if (live) R.color.tv_up else R.color.tv_flat)
        )
    }

    private fun showOhlc(candle: Candle) {
        val view = _binding ?: return
        if (!isAdded) return
        selectedCandle = candle
        val changePct = if (candle.open != 0.0) {
            (candle.close - candle.open) / candle.open * 100.0
        } else {
            0.0
        }
        val changeText = String.format(Locale.getDefault(), "%+.2f%%", changePct)
        val volumeText = if (candle.volume == 0.0) "—" else Notifier.formatPrice(candle.volume)
        view.ohlcLegend.text = buildString {
            append(getString(R.string.charts_ohlc_time, candleTimeFormat.format(Date(candle.time))))
            append("\n")
            append(
                getString(
                    R.string.charts_ohlc,
                    Notifier.formatPrice(candle.open),
                    Notifier.formatPrice(candle.high),
                    Notifier.formatPrice(candle.low),
                    Notifier.formatPrice(candle.close),
                    changeText,
                    volumeText
                )
            )
        }
        val colorRes = if (candle.close >= candle.open) R.color.tv_up else R.color.tv_down
        view.ohlcLegend.setTextColor(ContextCompat.getColor(requireContext(), colorRes))
        view.ohlcLegend.visibility = View.VISIBLE
    }

    private fun formatQuote(quote: Quote): String {
        val change = quote.changePct?.let { "%+.2f%%".format(it) } ?: "—"
        val sign = if (quote.isUp) "▲" else if (quote.isDown) "▼" else "•"
        return "$sign ${Notifier.formatPrice(quote.price)}  ($change)"
    }

    private fun isDarkTheme(): Boolean {
        val mode = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    private fun setLoading(loading: Boolean) {
        _binding?.chartProgress?.visibility = if (loading) View.VISIBLE else View.GONE
    }

    // ---- действия ------------------------------------------------------------------------

    private fun refreshWatchlistState(symbol: SymbolInfo) {
        lifecycleScope.launch {
            val items = runCatching { container().market.watchlist() }.getOrDefault(emptyList())
            if (!isAdded) return@launch
            isInWatchlist = items.any { it.symbolKey == symbol.quoteKey }
            _binding?.btnWatchlist?.text =
                getString(if (isInWatchlist) R.string.charts_in_watchlist else R.string.charts_add_watchlist_short)
        }
    }

    private fun addToWatchlist() {
        val symbol = info ?: return
        lifecycleScope.launch {
            container().market.addToWatchlist(symbol.quoteKey, symbol.name)
            container().sync.push()
            isInWatchlist = true
            _binding?.btnWatchlist?.text = getString(R.string.charts_in_watchlist)
            populateQuickSymbols()
            showMessage(getString(R.string.added_to_watchlist))
        }
    }

    private fun createAlert() {
        val symbol = info ?: return
        AlertDialogs.show(requireContext(), symbol.quoteKey, symbol.name, liveQuote?.price) { alert ->
            lifecycleScope.launch {
                container().alerts.save(alert)
                container().sync.push()
                showMessage(getString(R.string.alerts_add))
            }
        }
    }

    private fun exportData() {
        val symbol = info ?: return
        lifecycleScope.launch {
            val file = ExportActions.exportSymbol(requireContext(), symbol.quoteKey, symbol.name)
            if (!isAdded) return@launch
            if (file == null) {
                showMessage(getString(R.string.export_failed))
            } else {
                ExportActions.share(requireContext(), file)
            }
        }
    }

    private fun showMessage(message: String, retry: (() -> Unit)? = null) {
        val root = view ?: return
        val snackbar = Snackbar.make(root, message, Snackbar.LENGTH_LONG)
        if (retry != null) {
            snackbar.setAction(R.string.action_retry) { retry() }
        }
        snackbar.show()
    }

    companion object {
        private const val STATE_SYMBOL = "symbol"
        private const val OWNER_CHARTS = "charts"
        private const val DEFAULT_SYMBOL = "CRYPTO:BTC"

        /** Сколько свечей держим в живом ряду (как в начальной REST-загрузке). */
        private const val MAX_CANDLES = 400

        /** Хвост ряда для REST-сверки: последние сформированные бары. */
        private const val RECONCILE_TAIL_LIMIT = 12

        /** Пауза перед сверкой после ролловера — сервер успевает открыть новый бар. */
        private const val ROLLOVER_RECONCILE_DELAY_MS = 1_500L

        private val DEFAULT_TIMEFRAMES =
            listOf("1min", "5min", "15min", "30min", "1h", "4h", "1d", "1w", "1mo")

        /** Популярные инструменты ряда быстрого выбора, если watchlist пуст. Ключи — из документации API сайта. */
        private val DEFAULT_QUICK_SYMBOLS = listOf(
            "CRYPTO:BTC" to "BTC",
            "CRYPTO:ETH" to "ETH",
            "VIZ:GOLD" to "GOLD",
            "IDX:IMOEX" to "IMOEX"
        )

        /** Подписи таймфреймов как в TradingView: минуты строчно, часы/дни — акронимами. */
        private val TIMEFRAME_LABELS = mapOf(
            "1min" to "1м",
            "5min" to "5м",
            "15min" to "15м",
            "30min" to "30м",
            "1h" to "1Ч",
            "4h" to "4Ч",
            "1d" to "1Д",
            "1w" to "1Нед",
            "1mo" to "1Мес"
        )
    }
}

/** Простой список результатов поиска. */
private class SearchAdapter(
    private val onClick: (SearchHit) -> Unit
) : RecyclerView.Adapter<SearchAdapter.Holder>() {

    private val items = mutableListOf<SearchHit>()

    fun submit(newItems: List<SearchHit>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_search_result, parent, false)
        return viewHolder(parent, view)
    }

    private fun viewHolder(parent: ViewGroup, view: View): Holder {
        val holder = Holder(view)
        return holder
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val hit = items[position]
        holder.title.text = hit.symbol
        holder.subtitle.text = listOf(hit.name, hit.typeLabel).filter { it.isNotBlank() }.joinToString(" · ")
        holder.itemView.setOnClickListener { onClick(hit) }
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val title: android.widget.TextView = view.findViewById(R.id.result_title)
        val subtitle: android.widget.TextView = view.findViewById(R.id.result_subtitle)
    }
}
