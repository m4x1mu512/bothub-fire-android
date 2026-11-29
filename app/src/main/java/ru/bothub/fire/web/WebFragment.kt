package ru.bothub.fire.web

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
import ru.bothub.fire.App
import ru.bothub.fire.BuildConfig
import ru.bothub.fire.R
import ru.bothub.fire.data.prefs.Settings
import ru.bothub.fire.databinding.FragmentWebBinding
import ru.bothub.fire.export.ExportActions
import ru.bothub.fire.ui.alerts.AlertDialogs
import kotlin.coroutines.resume

/**
 * Лента BotHub FiRe в WebView.
 *
 * Страница отдаётся сайтом целиком (тот же движок, те же котировки в
 * реальном времени), а нативный слой добавляет своё:
 *  - тёмную тему — через родные темы сайта (`aurora` / `aurora-light`);
 *  - офлайн-режим — сохранённая копия последней открытой страницы;
 *  - мост: длинное нажатие на котировку открывает нативный диалог оповещения;
 *  - экспорт данных текущего инструмента в CSV и PDF.
 */
class WebFragment : Fragment(R.layout.fragment_web), FireBridge.Host {

    private var _binding: FragmentWebBinding? = null
    private val binding get() = _binding!!

    private lateinit var cache: OfflineCache
    private lateinit var bridge: FireBridge

    private var currentUrl: String = ""
    private var pendingSnapshot = false

    override fun onCreateView(
        inflater: android.view.LayoutInflater,
        container: android.view.ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentWebBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        cache = (requireActivity().application as App).container.offline
        bridge = FireBridge(this)

        setupWebView()
        binding.swipe.setOnRefreshListener { refresh() }
        updateOfflineBanner()

        if (savedInstanceState == null) {
            loadHome()
        } else {
            currentUrl = savedInstanceState.getString(STATE_URL, homeUrl())
            binding.web.restoreState(savedInstanceState)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_URL, currentUrl)
        binding.web.saveState(outState)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    // ---- WebView ----------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val web = binding.web
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = true
            userAgentString = "$userAgentString BothubFireApp/${BuildConfig.VERSION_NAME}"
        }
        web.addJavascriptInterface(bridge, "FireBridge")
        web.webViewClient = SiteClient()
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                binding.progress.progress = newProgress
                binding.progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }
        }
    }

    private inner class SiteClient : WebViewClient() {

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            return if (isSiteUrl(url)) {
                false
            } else {
                openExternally(url)
                true
            }
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            currentUrl = url
            binding.progress.visibility = View.VISIBLE
        }

        override fun onPageFinished(view: WebView, url: String) {
            currentUrl = url
            binding.progress.visibility = View.GONE
            binding.swipe.isRefreshing = false
            pushThemeToPage(currentThemeMode())
            injectBridge(view)
            if (cacheEnabled()) saveSnapshot(view, url)
            updateOfflineBanner()
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            if (!request.isForMainFrame) return
            binding.swipe.isRefreshing = false
            showOfflineFallback(view, request.url.toString())
        }
    }

    // ---- мост и тема ------------------------------------------------------------

    private fun injectBridge(view: WebView) {
        view.evaluateJavascript(HOOK_JS, null)
    }

    private fun pushThemeToPage(mode: String) {
        val theme = when (mode) {
            Settings.THEME_DARK -> "aurora"
            Settings.THEME_LIGHT -> "aurora-light"
            else -> if (isSystemDark()) "aurora" else "aurora-light"
        }
        val dark = theme == "aurora"
        binding.web.evaluateJavascript(
            """
            (function(){
              var d = document.documentElement;
              d.setAttribute('data-theme', '$theme');
              d.setAttribute('data-theme-dark', '${if (dark) 1 else 0}');
              d.setAttribute('data-theme-color', '${if (dark) "#07080d" else "#f4f5fb"}');
            })();
            """.trimIndent(),
            null
        )
    }

    /** Применяет тему к открытой странице — вызывается из главной Activity. */
    fun applyThemeToPage(mode: String) {
        pushThemeToPage(mode)
    }

    private fun currentThemeMode(): String =
        (requireActivity().application as App).container.settings.themeMode

    private fun isSystemDark(): Boolean {
        val mode = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    // ---- действия ---------------------------------------------------------------

    fun refresh() {
        if (!isOnline()) {
            showOfflineFallback(binding.web, currentUrl)
            binding.swipe.isRefreshing = false
            return
        }
        binding.swipe.isRefreshing = true
        binding.web.reload()
    }

    fun addCurrentToWatchlist() {
        lifecycleScope.launch {
            val ticker = currentTicker()
            if (ticker == null) {
                toast(getString(R.string.ticker_not_found))
                return@launch
            }
            val container = (requireActivity().application as App).container
            container.market.addToWatchlist(ticker.first, ticker.second)
            toast(getString(R.string.added_to_watchlist))
        }
    }

    fun createAlertForCurrent() {
        lifecycleScope.launch {
            val ticker = currentTicker()
            if (ticker == null) {
                toast(getString(R.string.ticker_not_found))
                return@launch
            }
            val price = currentPrice(ticker.first)
            AlertDialogs.show(requireContext(), ticker.first, ticker.second, price) { alert ->
                lifecycleScope.launch {
                    val container = (requireActivity().application as App).container
                    container.alerts.save(alert)
                    container.sync.push()
                    toast(getString(R.string.alerts_add))
                }
            }
        }
    }

    fun exportCurrent() {
        lifecycleScope.launch {
            val ticker = currentTicker()
            if (ticker == null) {
                toast(getString(R.string.ticker_not_found))
                return@launch
            }
            val file = ExportActions.exportSymbol(requireContext(), ticker.first, ticker.second)
            if (file == null) {
                toast(getString(R.string.export_failed))
            } else {
                ExportActions.share(requireContext(), file)
            }
        }
    }

    fun shareCurrent() {
        val url = currentUrl.ifBlank { homeUrl() }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "$url\n\nBotHub FiRe")
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share)))
    }

    fun openInBrowser() {
        openExternally(currentUrl.ifBlank { homeUrl() })
    }

    private fun openExternally(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    // ---- данные текущей страницы -------------------------------------------------

    /** Ключ и название котировки, показанной на странице (`CRYPTO:BTC`). */
    private suspend fun currentTicker(): Pair<String, String>? {
        val raw = evaluateJs("window.fireCurrentTicker ? window.fireCurrentTicker() : null") ?: return null
        val text = runCatching { JSONTokener(raw).nextValue() }.getOrNull() as? String ?: return null
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val key = obj.optString("key")
        if (key.isBlank()) return null
        return key to obj.optString("name", key)
    }

    /** Результат evaluateJavascript: строка, как её вернул бы JSON-парсер. */
    private suspend fun evaluateJs(script: String): String? =
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val web = _binding?.web
            if (web == null) {
                cont.resume(null)
                return@suspendCancellableCoroutine
            }
            web.evaluateJavascript(script) { raw ->
                val value = raw?.let { runCatching { JSONTokener(it).nextValue() }.getOrNull() }
                cont.resume(value as? String)
            }
        }

    private suspend fun currentPrice(symbolKey: String): Double? {
        val container = (requireActivity().application as App).container
        return runCatching {
            container.market.quotes(listOf(symbolKey)).firstOrNull()?.price
        }.getOrNull()
    }

    // ---- офлайн ------------------------------------------------------------------

    private fun isOnline(): Boolean {
        val cm = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun cacheEnabled(): Boolean =
        (requireActivity().application as App).container.settings.offlineCacheEnabled

    private fun showOfflineFallback(view: WebView, url: String) {
        val saved = cache.load(url) ?: cache.load(homeUrl())
        if (saved.isNullOrBlank()) {
            updateOfflineBanner()
            return
        }
        view.loadDataWithBaseURL(url, saved, "text/html", "utf-8", null)
        toast(getString(R.string.offline_banner))
    }

    private fun saveSnapshot(view: WebView, url: String) {
        lifecycleScope.launch {
            val html = evaluateJs("document.documentElement.outerHTML") ?: return@launch
            val title = evaluateJs("document.title").orEmpty()
            withContext(Dispatchers.IO) {
                if (cache.save(url, title, html)) {
                    cache.index(url, title, html.toByteArray().size.toLong())
                }
            }
        }
    }

    private fun updateOfflineBanner() {
        binding.offlineBanner.visibility = if (isOnline()) View.GONE else View.VISIBLE
    }

    private fun toast(message: String) {
        view?.let { Snackbar.make(it, message, Snackbar.LENGTH_LONG).show() }
    }

    // ---- мост --------------------------------------------------------------------

    override fun onTickerLongPressed(symbolKey: String, symbolName: String) {
        lifecycleScope.launch {
            val price = currentPrice(symbolKey)
            AlertDialogs.show(requireContext(), symbolKey, symbolName, price) { alert ->
                lifecycleScope.launch {
                    val container = (requireActivity().application as App).container
                    container.alerts.save(alert)
                    container.sync.push()
                    toast(getString(R.string.alerts_add))
                }
            }
        }
    }

    override fun onNativeToast(message: String) {
        toast(message)
    }

    /** Открывает главную страницу сайта. */
    private fun loadHome() {
        binding.web.loadUrl(homeUrl())
    }

    private fun homeUrl(): String = "${BuildConfig.SITE_URL.trimEnd('/')}/ru"

    private fun isSiteUrl(url: String): Boolean {
        val host = Uri.parse(url).host ?: return false
        val baseHost = Uri.parse(BuildConfig.SITE_URL).host ?: return false
        return host == baseHost || host.endsWith(".$baseHost")
    }

    companion object {
        private const val STATE_URL = "current_url"

        /**
         * Внедряемый скрипт: отдаёт текущий тикер и перехватывает долгое
         * нажатие на элементы с котировками (`data-rt`).
         */
        private const val HOOK_JS = """
(function(){
  window.fireCurrentTicker = function(){
    var el = document.querySelector('[data-rt]');
    if (!el) return null;
    var key = el.getAttribute('data-rt');
    var name = el.getAttribute('data-name') || (el.textContent || '').trim() || key;
    return JSON.stringify({key: key, name: name});
  };
  if (window.__fireBridgeHooked) return;
  window.__fireBridgeHooked = true;
  document.addEventListener('contextmenu', function(e){
    var t = e.target;
    var el = (t && t.closest) ? t.closest('[data-rt]') : null;
    if (!el) return;
    e.preventDefault();
    try {
      var key = el.getAttribute('data-rt');
      var name = el.getAttribute('data-name') || (el.textContent || '').trim() || key;
      FireBridge.tickerLongPressed(key, name);
    } catch (err) {}
  }, true);
})();
"""
    }
}
