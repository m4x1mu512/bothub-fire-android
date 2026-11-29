package ru.bothub.fire.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatDelegate
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import ru.bothub.fire.App
import ru.bothub.fire.BuildConfig
import ru.bothub.fire.R
import ru.bothub.fire.data.prefs.Settings
import ru.bothub.fire.databinding.FragmentSettingsBinding
import ru.bothub.fire.export.ExportActions
import ru.bothub.fire.notify.AlertScheduler
import ru.bothub.fire.notify.LiveMonitorService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Настройки: аккаунт и синхронизация, оформление, уведомления, офлайн-кэш, экспорт.
 */
class SettingsFragment : Fragment(R.layout.fragment_settings) {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val container = (requireActivity().application as App).container
        val settings = container.settings

        // ---- аккаунт ------------------------------------------------------------
        val user = container.auth.currentUser
        binding.accountEmail.text = user?.email ?: getString(R.string.settings_sync_unavailable)
        binding.btnSignIn.text = if (user != null) getString(R.string.settings_sign_out)
        else getString(R.string.settings_sign_in)
        binding.btnSignIn.isEnabled = user != null || container.auth.isAvailable
        binding.btnSignIn.setOnClickListener { onAccountClick() }
        binding.btnSync.setOnClickListener { onSyncClick() }
        updateSyncStatus()

        // ---- оформление ---------------------------------------------------------
        binding.switchDark.isChecked = settings.themeMode == Settings.THEME_DARK
        binding.switchDark.setOnClickListener {
            val mode = if (binding.switchDark.isChecked) Settings.THEME_DARK else Settings.THEME_LIGHT
            settings.themeMode = mode
            AppCompatDelegate.setDefaultNightMode(
                if (mode == Settings.THEME_DARK) AppCompatDelegate.MODE_NIGHT_YES
                else AppCompatDelegate.MODE_NIGHT_NO
            )
            (activity as? ru.bothub.fire.MainActivity)?.applyThemeToPage(mode)
        }

        if (settings.language == "en") binding.langEn.isChecked = true else binding.langRu.isChecked = true
        binding.languageGroup.setOnCheckedChangeListener { _, checkedId ->
            val lang = if (checkedId == R.id.lang_en) "en" else "ru"
            if (settings.language != lang) {
                settings.language = lang
                toast("Язык сайта: ${if (lang == "en") "English" else "Русский"}")
            }
        }

        // ---- уведомления --------------------------------------------------------
        binding.switchMonitor.isChecked = settings.backgroundMonitor
        binding.switchMonitor.setOnClickListener {
            val enabled = binding.switchMonitor.isChecked
            settings.backgroundMonitor = enabled
            if (enabled) {
                LiveMonitorService.start(requireContext())
            } else {
                LiveMonitorService.stop(requireContext())
            }
        }

        binding.switchNews.isChecked = settings.newsAlertsEnabled
        binding.switchNews.setOnClickListener {
            settings.newsAlertsEnabled = binding.switchNews.isChecked
        }

        binding.sliderImportance.value = settings.minNewsImportance.toFloat()
        binding.labelImportance.text = getString(R.string.importance, settings.minNewsImportance)
        binding.sliderImportance.addOnChangeListener { _, value, _ ->
            settings.minNewsImportance = value.toInt()
            binding.labelImportance.text = getString(R.string.importance, settings.minNewsImportance)
        }

        binding.sliderJump.value = settings.priceJumpThreshold.toFloat()
        binding.labelJump.text = getString(R.string.settings_price_jump, settings.priceJumpThreshold.toInt())
        binding.sliderJump.addOnChangeListener { _, value, _ ->
            settings.priceJumpThreshold = value.toDouble()
            binding.labelJump.text = getString(R.string.settings_price_jump, value.toInt())
        }

        // ---- офлайн -------------------------------------------------------------
        binding.switchOffline.isChecked = settings.offlineCacheEnabled
        binding.switchOffline.setOnClickListener {
            settings.offlineCacheEnabled = binding.switchOffline.isChecked
        }
        updateCacheSize()
        binding.btnClearCache.setOnClickListener {
            lifecycleScope.launch {
                container.offline.clear()
                updateCacheSize()
                toast(getString(R.string.settings_clear_cache))
            }
        }

        // ---- экспорт ------------------------------------------------------------
        binding.btnExportCsv.setOnClickListener { exportCsv() }
        binding.btnExportPdf.setOnClickListener { exportPdf() }

        // ---- о приложении --------------------------------------------------------
        binding.aboutVersion.text = getString(R.string.settings_version, BuildConfig.VERSION_NAME)

        AlertScheduler.schedule(requireContext())
    }

    override fun onResume() {
        super.onResume()
        updateCacheSize()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    // ---- действия -----------------------------------------------------------------

    private fun onAccountClick() {
        val container = (requireActivity().application as App).container
        if (container.auth.currentUser != null) {
            container.auth.signOut()
            binding.accountEmail.text = getString(R.string.settings_sync_unavailable)
            binding.btnSignIn.text = getString(R.string.settings_sign_in)
            toast(getString(R.string.settings_sign_out))
            return
        }
        if (!container.auth.isAvailable) {
            toast(getString(R.string.settings_sync_unavailable))
            return
        }
        lifecycleScope.launch {
            val result = container.auth.signIn(requireActivity())
            result.onSuccess { user ->
                binding.accountEmail.text = user.email ?: user.displayName.orEmpty()
                binding.btnSignIn.text = getString(R.string.settings_sign_out)
                toast(getString(R.string.signed_in_as, user.email ?: user.displayName.orEmpty()))
                container.sync.sync()
                updateSyncStatus()
            }.onFailure { error ->
                toast(getString(R.string.sign_in_failed, error.message ?: "неизвестная ошибка"))
            }
        }
    }

    private fun onSyncClick() {
        val container = (requireActivity().application as App).container
        if (!container.sync.isEnabled) {
            toast(getString(R.string.settings_sync_unavailable))
            return
        }
        lifecycleScope.launch {
            val ok = container.sync.sync()
            toast(if (ok) getString(R.string.sync_done) else getString(R.string.settings_sync_unavailable))
            updateSyncStatus()
        }
    }

    private fun updateSyncStatus() {
        val container = (requireActivity().application as App).container
        val last = container.settings.lastSyncAt
        binding.syncStatus.text = when {
            !container.sync.isEnabled -> getString(R.string.settings_sync_unavailable)
            last <= 0 -> getString(R.string.settings_sync_never)
            else -> getString(
                R.string.settings_sync_last,
                SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(last))
            )
        }
    }

    private fun updateCacheSize() {
        val bytes = (requireActivity().application as App).container.offline.totalBytes()
        binding.cacheSize.text = getString(R.string.settings_cache_size, formatBytes(bytes))
    }

    private fun exportCsv() {
        lifecycleScope.launch {
            val file = ExportActions.exportWatchlist(requireContext())
            if (file == null) toast(getString(R.string.export_failed)) else ExportActions.share(requireContext(), file)
        }
    }

    private fun exportPdf() {
        lifecycleScope.launch {
            val container = (requireActivity().application as App).container
            val items = container.market.watchlist()
            val symbolKey = items.firstOrNull()?.symbolKey ?: "CRYPTO:BTC"
            val name = items.firstOrNull()?.symbolName ?: "Bitcoin"
            val file = ExportActions.exportSymbol(requireContext(), symbolKey, name)
            if (file == null) toast(getString(R.string.export_failed)) else ExportActions.share(requireContext(), file)
        }
    }

    private fun toast(message: String) {
        view?.let { Snackbar.make(it, message, Snackbar.LENGTH_LONG).show() }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f МБ", bytes / 1024.0 / 1024.0)
        bytes >= 1024 -> String.format(Locale.US, "%.0f КБ", bytes / 1024.0)
        else -> "$bytes Б"
    }
}
