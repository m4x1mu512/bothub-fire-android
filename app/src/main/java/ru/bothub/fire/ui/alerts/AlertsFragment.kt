package ru.bothub.fire.ui.alerts

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import ru.bothub.fire.App
import ru.bothub.fire.R
import ru.bothub.fire.data.model.AlertCondition
import ru.bothub.fire.data.model.NewsStory
import ru.bothub.fire.data.model.PriceAlert
import ru.bothub.fire.databinding.FragmentAlertsBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Экран оповещений: пользовательские ценовые уровни и лента важных новостей.
 */
class AlertsFragment : Fragment(R.layout.fragment_alerts) {

    private var _binding: FragmentAlertsBinding? = null
    private val binding get() = _binding!!

    private val alertsAdapter = AlertsAdapter { alert -> onDelete(alert) }
    private val newsAdapter = NewsAdapter { story -> onNewsClick(story) }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAlertsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.alertsList.layoutManager = LinearLayoutManager(requireContext())
        binding.alertsList.adapter = alertsAdapter
        binding.newsList.layoutManager = LinearLayoutManager(requireContext())
        binding.newsList.adapter = newsAdapter

        binding.fabAdd.setOnClickListener { addAlert() }
        refresh()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    /** Обновляет и оповещения, и новости. */
    fun refresh() {
        lifecycleScope.launch {
            val container = (requireActivity().application as App).container
            val alerts = container.alerts.all()
            if (!isAdded) return@launch
            alertsAdapter.submit(alerts)
            binding.alertsEmpty.visibility = if (alerts.isEmpty()) View.VISIBLE else View.GONE
            binding.alertsList.visibility = if (alerts.isEmpty()) View.GONE else View.VISIBLE

            val stories = runCatching {
                container.news.fetch(minImportance = container.settings.minNewsImportance)
            }.getOrNull() ?: container.news.cached()
            if (!isAdded) return@launch
            newsAdapter.submit(stories)
            binding.newsEmpty.visibility = if (stories.isEmpty()) View.VISIBLE else View.GONE
            binding.newsList.visibility = if (stories.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun addAlert() {
        val container = (requireActivity().application as App).container
        lifecycleScope.launch {
            val watchlist = container.market.watchlist()
            val symbolKey = watchlist.firstOrNull()?.symbolKey ?: "CRYPTO:BTC"
            val symbolName = watchlist.firstOrNull()?.symbolName ?: "Bitcoin"
            val price = runCatching {
                container.market.quotes(listOf(symbolKey)).firstOrNull()?.price
            }.getOrNull()
            AlertDialogs.show(requireContext(), symbolKey, symbolName, price) { alert ->
                lifecycleScope.launch {
                    container.alerts.save(alert)
                    container.sync.push()
                    refresh()
                }
            }
        }
    }

    private fun onDelete(alert: PriceAlert) {
        lifecycleScope.launch {
            val container = (requireActivity().application as App).container
            container.alerts.delete(alert.id)
            container.sync.push()
            refresh()
        }
    }

    private fun onNewsClick(story: NewsStory) {
        val url = story.url ?: return
        runCatching {
            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        }
    }

    private fun showMessage(message: String) {
        view?.let { Snackbar.make(it, message, Snackbar.LENGTH_LONG).show() }
    }
}

/** Список пользовательских оповещений. */
class AlertsAdapter(
    private val onDelete: (PriceAlert) -> Unit
) : RecyclerView.Adapter<AlertsAdapter.Holder>() {

    private val items = mutableListOf<PriceAlert>()

    fun submit(newItems: List<PriceAlert>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_alert, parent, false)
        return Holder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val alert = items[position]
        holder.title.text = alert.symbolName.ifBlank { alert.symbolKey }
        holder.subtitle.text = describe(alert)
        holder.state.text = if (alert.enabled) {
            holder.itemView.context.getString(R.string.alerts_enabled)
        } else {
            holder.itemView.context.getString(R.string.alerts_disabled)
        }
        holder.delete.setOnClickListener { onDelete(alert) }
    }

    private fun describe(alert: PriceAlert): String {
        val level = when (alert.condition) {
            AlertCondition.ABOVE -> "≥ ${ru.bothub.fire.notify.Notifier.formatPrice(alert.targetPrice)}"
            AlertCondition.BELOW -> "≤ ${ru.bothub.fire.notify.Notifier.formatPrice(alert.targetPrice)}"
            AlertCondition.CHANGE_UP -> "изменение ≥ +${alert.changePct ?: alert.targetPrice}%"
            AlertCondition.CHANGE_DOWN -> "изменение ≤ −${alert.changePct ?: alert.targetPrice}%"
        }
        val note = alert.note?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
        return "$level$note"
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.title)
        val subtitle: TextView = view.findViewById(R.id.subtitle)
        val state: TextView = view.findViewById(R.id.state)
        val delete: View = view.findViewById(R.id.delete)
    }
}

/** Лента важных новостей. */
class NewsAdapter(
    private val onClick: (NewsStory) -> Unit
) : RecyclerView.Adapter<NewsAdapter.Holder>() {

    private val items = mutableListOf<NewsStory>()
    private val dateFormat = SimpleDateFormat("d MMM, HH:mm", Locale("ru", "RU"))

    fun submit(newItems: List<NewsStory>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_news, parent, false)
        return Holder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val story = items[position]
        holder.importance.text = holder.itemView.context.getString(R.string.importance, story.importance)
        holder.title.text = story.title
        holder.summary.text = story.summary
        val time = if (story.firstAt > 0) dateFormat.format(Date(story.firstAt)) else ""
        val topic = story.topic.ifBlank { story.region }
        holder.meta.text = listOf(topic, time, story.tickers.joinToString(", "))
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        holder.itemView.setOnClickListener { onClick(story) }
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val importance: TextView = view.findViewById(R.id.importance)
        val title: TextView = view.findViewById(R.id.title)
        val summary: TextView = view.findViewById(R.id.summary)
        val meta: TextView = view.findViewById(R.id.meta)
    }
}
