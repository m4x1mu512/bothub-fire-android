package ru.bothub.fire.ui.charts

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.core.widget.addTextChangedListener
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
import ru.bothub.fire.databinding.FragmentChartsBinding
import ru.bothub.fire.export.ExportActions
import ru.bothub.fire.notify.Notifier
import ru.bothub.fire.ui.alerts.AlertDialogs

/**
 * Экран графиков: поиск инструмента, таймфреймы, живой график и экспорт.
 *
 * График рисуется собственным `ChartView` (свечи из `/api/chart/candles`),
 * а последняя цена подтягивается из живого WebSocket-фида — то есть график
 * обновляется в реальном времени, без перезагрузки страницы.
 */
class ChartsFragment : Fragment(R.layout.fragment_charts) {

    private var _binding: FragmentChartsBinding? = null
    private val binding get() = _binding!!

    private var searchJob: Job? = null
    private var liveJob: Job? = null
    private var info: SymbolInfo? = null
    private var liveQuote: Quote? = null
    private var candles: List<Candle> = emptyList()

    private val adapter = SearchAdapter { hit -> onSearchResult(hit) }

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

        buildTimeframeChips()

        val saved = savedInstanceState?.getString(STATE_SYMBOL)
        if (saved != null) showSymbol(saved) else showMessage(getString(R.string.charts_empty))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        info?.let { outState.putString(STATE_SYMBOL, it.quoteKey) }
    }

    override fun onDestroyView() {
        liveJob?.cancel()
        liveJob = null
        (requireActivity().application as App).container.liveFeed.unsubscribe(OWNER_CHARTS)
        _binding = null
        super.onDestroyView()
    }

    /** Открывает инструмент по ключу `РЫНОК:ИНСТРУМЕНТ`. */
    fun showSymbol(symbolKey: String) {
        lifecycleScope.launch {
            val container = (requireActivity().application as App).container
            val loaded = runCatching { container.market.symbol(symbolKey) }.getOrNull()
            if (loaded == null) {
                showMessage(getString(R.string.charts_load_error))
                return@launch
            }
            info = loaded
            val view = _binding ?: return@launch
            view.symbolTitle.text = loaded.label.ifBlank { loaded.name }
            view.symbolTitle.visibility = View.VISIBLE
            loadCandles(loaded)
        }
    }

    // ---- поиск --------------------------------------------------------------------

    private suspend fun performSearch(query: String) {
        val container = (requireActivity().application as App).container
        val hits = container.market.search(query)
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

    // ---- график -------------------------------------------------------------------

    private fun buildTimeframeChips() {
        val frames = listOf("1min", "5min", "15min", "30min", "1h", "4h", "1d", "1w", "1mo")
        binding.timeframes.removeAllViews()
        frames.forEach { tf ->
            val chip = Chip(requireContext()).apply {
                text = tf
                isCheckable = true
                isChecked = tf == "1d"
                tag = tf
                setOnClickListener { loadCandles(info, tf) }
            }
            binding.timeframes.addView(chip)
        }
    }

    private fun loadCandles(symbol: SymbolInfo?, timeframe: String? = null) {
        val target = symbol ?: return
        val tf = timeframe ?: selectedTimeframe()
        lifecycleScope.launch {
            val container = (requireActivity().application as App).container
            val series = runCatching { container.market.candles(target, tf) }.getOrNull()
            if (!isAdded) return@launch
            if (series == null || series.candles.isEmpty()) {
                showMessage(getString(R.string.charts_load_error))
                return@launch
            }
            candles = series.candles
            val view = _binding ?: return@launch
            view.chart.setData(candles, liveQuote?.price)
            view.chart.setDark(isDarkTheme())
            view.status.text = "${candles.size} свечей · ${tf}"
            subscribeLive(target.quoteKey)
        }
    }

    private fun selectedTimeframe(): String {
        val checked = binding.timeframes.checkedChipId
        val chip = binding.timeframes.findViewById<Chip>(checked)
        return (chip?.tag as? String) ?: "1d"
    }

    private fun subscribeLive(symbolKey: String) {
        val container = (requireActivity().application as App).container
        container.liveFeed.subscribe(OWNER_CHARTS, listOf(symbolKey))
        liveJob?.cancel()
        liveJob = lifecycleScope.launch {
            container.liveFeed.ticks.collect { tick ->
                if (tick.quote.key != symbolKey) return@collect
                liveQuote = tick.quote
                val view = _binding ?: return@collect
                view.chart.setData(candles, tick.quote.price)
                view.symbolPrice.text = formatQuote(tick.quote)
                view.symbolPrice.visibility = View.VISIBLE
                view.status.text = getString(R.string.charts_live)
            }
        }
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

    // ---- действия -----------------------------------------------------------------

    private fun addToWatchlist() {
        val symbol = info ?: return
        lifecycleScope.launch {
            val container = (requireActivity().application as App).container
            container.market.addToWatchlist(symbol.quoteKey, symbol.name)
            container.sync.push()
            showMessage(getString(R.string.added_to_watchlist))
        }
    }

    private fun createAlert() {
        val symbol = info ?: return
        AlertDialogs.show(requireContext(), symbol.quoteKey, symbol.name, liveQuote?.price) { alert ->
            lifecycleScope.launch {
                val container = (requireActivity().application as App).container
                container.alerts.save(alert)
                container.sync.push()
                showMessage(getString(R.string.alerts_add))
            }
        }
    }

    private fun exportData() {
        val symbol = info ?: return
        lifecycleScope.launch {
            val file = ExportActions.exportSymbol(requireContext(), symbol.quoteKey, symbol.name)
            if (file == null) {
                showMessage(getString(R.string.export_failed))
            } else {
                ExportActions.share(requireContext(), file)
            }
        }
    }

    private fun showMessage(message: String) {
        view?.let { Snackbar.make(it, message, Snackbar.LENGTH_LONG).show() }
    }

    companion object {
        private const val STATE_SYMBOL = "symbol"
        private const val OWNER_CHARTS = "charts"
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
        return Holder(view)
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
