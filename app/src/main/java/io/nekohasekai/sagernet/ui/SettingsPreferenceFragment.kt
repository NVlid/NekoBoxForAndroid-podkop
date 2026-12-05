package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.core.app.ActivityCompat
import androidx.preference.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.AutoUrlTester
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.utils.Theme
import moe.matsuri.nb4a.ui.*

class SettingsPreferenceFragment : PreferenceFragmentCompat() {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        listView.layoutManager = FixedLinearLayoutManager(listView)
    }

    private val reloadListener = Preference.OnPreferenceChangeListener { _, _ ->
        needReload()
        true
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.preferenceDataStore = DataStore.configurationStore
        DataStore.initGlobal()
        setPreferencesFromResource(R.xml.global_preferences, rootKey)

        when (rootKey) {
            "settingsGeneral" -> bindGeneral()
            "settingsAppearance" -> bindAppearance()
            "settingsInbound" -> bindInbound()
            "settingsTun" -> bindVpn()
            "settingsRouting" -> bindRouting()
            "settingsDns" -> reloadOn(
                Key.REMOTE_DNS, Key.DIRECT_DNS, Key.ENABLE_DNS_ROUTING, Key.ENABLE_FAKEDNS
            )
            "settingsTesting" -> bindTesting()
            "settingsSubscriptions" -> bindSubscriptions()
            "settingsCore" -> bindCore()
            "settingsDiagnostics" -> bindDiagnostics()
        }
    }

    override fun onNavigateToScreen(preferenceScreen: PreferenceScreen) {
        (requireParentFragment() as SettingsFragment).openScreen(preferenceScreen.key)
    }

    private fun reloadOn(vararg keys: String) {
        for (key in keys) {
            findPreference<Preference>(key)!!.onPreferenceChangeListener = reloadListener
        }
    }

    private fun bindGeneral() {
        findPreference<Preference>(Key.SERVICE_MODE)!!.setOnPreferenceChangeListener { _, _ ->
            if (DataStore.serviceState.started) SagerNet.stopService()
            true
        }
    }

    private fun bindAppearance() {
        val appTheme = findPreference<ColorPickerPreference>(Key.APP_THEME)!!
        appTheme.setOnPreferenceChangeListener { _, newTheme ->
            if (DataStore.serviceState.started) {
                SagerNet.reloadService()
            }
            val theme = Theme.getTheme(newTheme as Int)
            app.setTheme(theme)
            requireActivity().apply {
                setTheme(theme)
                ActivityCompat.recreate(this)
            }
            true
        }

        val nightTheme = findPreference<SimpleMenuPreference>(Key.NIGHT_THEME)!!
        nightTheme.setOnPreferenceChangeListener { _, newTheme ->
            Theme.currentNightMode = (newTheme as String).toInt()
            Theme.applyNightTheme()
            true
        }
        val profileTrafficStatistics =
            findPreference<SwitchPreference>(Key.PROFILE_TRAFFIC_STATISTICS)!!
        val speedInterval = findPreference<SimpleMenuPreference>(Key.SPEED_INTERVAL)!!
        profileTrafficStatistics.isEnabled = speedInterval.value != "0"
        speedInterval.setOnPreferenceChangeListener { _, newValue ->
            profileTrafficStatistics.isEnabled = newValue.toString() != "0"
            needReload()
            true
        }
        reloadOn(Key.SHOW_DIRECT_SPEED)
    }

    private fun bindInbound() {
        findPreference<EditTextPreference>(Key.MIXED_PORT)!!
            .setOnBindEditTextListener(EditTextPreferenceModifiers.Port)
        reloadOn(Key.MIXED_PORT, Key.APPEND_HTTP_PROXY, Key.ALLOW_ACCESS)
    }

    private fun bindVpn() {
        if (Build.VERSION.SDK_INT < 28) {
            findPreference<Preference>(Key.METERED_NETWORK)!!.remove()
        }
        reloadOn(Key.TUN_IMPLEMENTATION, Key.MTU, Key.IPV6_MODE)
    }

    private fun bindRouting() {
        findPreference<SwitchPreference>(Key.PROXY_APPS)!!.setOnPreferenceChangeListener { _, newValue ->
            startActivity(Intent(activity, AppManagerActivity::class.java))
            if (newValue as Boolean) DataStore.dirty = true
            newValue
        }
        reloadOn(Key.BYPASS_LAN, Key.BYPASS_LAN_IN_CORE, Key.TRAFFIC_SNIFFING, Key.RESOLVE_DESTINATION)
    }

    private fun bindTesting() {
        val enabled = findPreference<SwitchPreference>(Key.AUTO_URL_TEST_ENABLED)!!
        val interval = findPreference<EditTextPreference>(Key.AUTO_URL_TEST_INTERVAL)!!
        val autoSelect = findPreference<SwitchPreference>(Key.AUTO_SELECT_BEST_PROFILE)!!

        interval.setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        interval.isEnabled = enabled.isChecked
        autoSelect.isEnabled = enabled.isChecked
        enabled.setOnPreferenceChangeListener { _, newValue ->
            val isEnabled = newValue as Boolean
            interval.isEnabled = isEnabled
            autoSelect.isEnabled = isEnabled
            scheduleUrlTestUpdate()
            true
        }
        interval.setOnPreferenceChangeListener { _, newValue ->
            val minutes = newValue.toString().toIntOrNull()
            if (minutes == null || minutes !in 15..1440) {
                MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.auto_url_test_interval_invalid)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                false
            } else {
                scheduleUrlTestUpdate()
                true
            }
        }
    }

    private fun scheduleUrlTestUpdate() {
        view?.post {
            runOnDefaultDispatcher { AutoUrlTester.reconfigureUpdater() }
        }
    }

    private fun bindCore() {
        findPreference<EditConfigPreference>(Key.GLOBAL_CUSTOM_CONFIG)!!.useConfigStore(Key.GLOBAL_CUSTOM_CONFIG)
        findPreference<SwitchPreference>(Key.ENABLE_CLASH_API)!!.setOnPreferenceChangeListener { _, newValue ->
            (activity as MainActivity?)?.refreshNavMenu(newValue as Boolean)
            needReload()
            true
        }
        reloadOn(Key.ACQUIRE_WAKE_LOCK, Key.GLOBAL_CUSTOM_CONFIG)
    }

    private fun bindDiagnostics() {
        val logLevel = findPreference<LongClickListPreference>(Key.LOG_LEVEL)!!
        logLevel.dialogLayoutResource = R.layout.layout_loglevel_help
        logLevel.setOnPreferenceChangeListener { _, _ ->
            needRestart()
            true
        }
        logLevel.setOnLongClickListener {
            if (context == null) return@setOnLongClickListener true

            val view = EditText(context).apply {
                inputType = EditorInfo.TYPE_CLASS_NUMBER
                var size = DataStore.logBufSize
                if (size == 0) size = 50
                setText(size.toString())
            }

            MaterialAlertDialogBuilder(requireContext()).setTitle("Log buffer size (kb)")
                .setView(view)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    DataStore.logBufSize = view.text.toString().toInt()
                    if (DataStore.logBufSize <= 0) DataStore.logBufSize = 50
                    needRestart()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
    }

    private fun bindSubscriptions() {
        val subscriptionHwid = findPreference<EditTextPreference>(Key.SUBSCRIPTION_HWID)!!
        val subscriptionDeviceName = findPreference<EditTextPreference>(Key.SUBSCRIPTION_DEVICE_NAME)!!
        val hwidPattern = Regex("^[a-zA-Z0-9=-]{10,64}$")
        subscriptionHwid.setOnPreferenceChangeListener { _, newValue ->
            val value = newValue.toString().trim()
            if (value.isNotEmpty() && !hwidPattern.matches(value)) {
                MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.subscription_hwid_invalid)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                false
            } else {
                true
            }
        }
        subscriptionDeviceName.setOnPreferenceChangeListener { _, newValue ->
            val value = newValue.toString().trim()
            if (value.length > 64 || value.contains('\n') || value.contains('\r')) {
                MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.subscription_device_name_invalid)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                false
            } else {
                true
            }
        }
    }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        if (preference !is EditTextPreference ||
            (preference.key != Key.REMOTE_DNS && preference.key != Key.DIRECT_DNS)
        ) {
            super.onDisplayPreferenceDialog(preference)
            return
        }

        val presets = listOf(
            "Quad9 (DoT)" to getString(R.string.dns_default_server),
            "Quad9 (DoH)" to "https://dns.quad9.net/dns-query",
            "Cloudflare (DoH)" to "https://cloudflare-dns.com/dns-query",
            "Google Public DNS (DoH)" to "https://dns.google/dns-query",
            "AdGuard DNS (DoH)" to "https://dns.adguard-dns.com/dns-query",
            "OpenDNS (DoH)" to "https://doh.opendns.com/dns-query",
        )
        val entries = presets.map { it.first } + getString(R.string.dns_custom_server)
        val selected = presets.indexOfFirst { it.second == preference.text }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(preference.title)
            .setSingleChoiceItems(
                entries.toTypedArray(), if (selected == -1) presets.size else selected
            ) { dialog, index ->
                dialog.dismiss()
                val preset = presets.getOrNull(index)
                if (preset == null) {
                    super.onDisplayPreferenceDialog(preference)
                } else {
                    val address = preset.second
                    if (address != preference.text && preference.callChangeListener(address)) {
                        preference.text = address
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()

        when (preferenceScreen.key) {
            "settingsRouting" -> findPreference<SwitchPreference>(Key.PROXY_APPS)!!.isChecked = DataStore.proxyApps
            "settingsCore" -> findPreference<EditConfigPreference>(Key.GLOBAL_CUSTOM_CONFIG)!!.notifyChanged()
        }
    }

}
