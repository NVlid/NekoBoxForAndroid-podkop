package io.nekohasekai.sagernet.ui.profile

import android.os.Bundle
import android.text.InputType
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceFragmentCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.fmt.wireguard.parseNativeWireGuard
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import moe.matsuri.nb4a.proxy.PreferenceBinding
import moe.matsuri.nb4a.proxy.PreferenceBindingManager
import moe.matsuri.nb4a.proxy.Type

class NativeWireGuardSettingsActivity : ProfileSettingsActivity<WireGuardBean>() {
    private val binding = PreferenceBindingManager()
    init {
        binding.add(PreferenceBinding(Type.Text, "name"))
    }

    private val config = binding.add(PreferenceBinding(Type.Text, "nativeConfig"))

    override fun createEntity() = WireGuardBean().apply {
        amnezia = true
        nativeConfig = ""
    }

    override fun WireGuardBean.init() = binding.writeToCacheAll(this)

    override fun WireGuardBean.serialize() {
        binding.fromCacheAll(this)
        val parsed = parseNativeWireGuard(nativeConfig.orEmpty(), forceAmnezia = amnezia)
        amnezia = parsed.amnezia
        serverAddress = parsed.endpoint.peers.first().address
        serverPort = parsed.endpoint.peers.first().port
        initializeDefaultValues()
    }

    override suspend fun saveAndExit() {
        try {
            val existing = proxyEntity?.requireBean() as? WireGuardBean
            val amnezia = existing?.amnezia ?: true
            val parsed = parseNativeWireGuard(
                DataStore.profileCacheStore.getString("nativeConfig").orEmpty(), amnezia
            )
            require(amnezia || !parsed.amnezia) { "Create an AmneziaWG profile to use AmneziaWG fields" }
        } catch (error: IllegalArgumentException) {
            onMainDispatcher {
                Toast.makeText(this@NativeWireGuardSettingsActivity, error.message, Toast.LENGTH_LONG).show()
            }
            return
        }
        super.saveAndExit()
    }

    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.native_wireguard_preferences)
        binding.setPreferenceFragment(this)
        (config.preference as EditTextPreference).apply {
            summaryProvider = PasswordSummaryProvider
            setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                it.minLines = 8
            }
        }
    }
}
