package io.nekohasekai.sagernet.utils

import android.annotation.TargetApi
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import libcore.Libcore
import java.net.NetworkInterface

object DefaultNetworkListener {
    // Keep listener registration and updates ordered on the main thread.
    private val listeners = mutableMapOf<Any, (Network?, LinkProperties?) -> Unit>()
    private var callback: Callback? = null
    private var currentNetwork: Network? = null
    private var currentLink: LinkProperties? = null

    suspend fun start(key: Any, listener: (Network?, LinkProperties?) -> Unit) =
        onMainDispatcher {
            if (listeners.isEmpty()) register()
            listeners[key] = listener
            listener(currentNetwork, currentLink)
        }

    suspend fun stop(key: Any) = onMainDispatcher {
        if (listeners.remove(key) == null || listeners.isNotEmpty()) return@onMainDispatcher
        val registration = callback
        callback = null
        update(null, null)
        registration?.let(SagerNet.connectivity::unregisterNetworkCallback)
    }

    private fun update(network: Network?, link: LinkProperties?) {
        if (currentNetwork == network && currentLink == link) return
        currentNetwork = network
        currentLink = link
        listeners.values.forEach { it(network, link) }
        when {
            network == null -> Libcore.updateDefaultInterface("", 0)
            link?.interfaceName != null -> {
                val name = link.interfaceName
                val index = runCatching { NetworkInterface.getByName(name)?.index }.getOrNull()
                Libcore.updateDefaultInterface(name, index ?: 0)
            }
        }
    }

    private class Callback : ConnectivityManager.NetworkCallback() {
        private fun dispatch(block: () -> Unit) {
            // Older Android versions invoke callbacks on the connectivity thread.
            mainHandler.post { if (callback === this) block() }
        }

        override fun onAvailable(network: Network) = dispatch {
            // API 26+ follows onAvailable with onLinkPropertiesChanged.
            val link = if (Build.VERSION.SDK_INT < 26) {
                SagerNet.connectivity.getLinkProperties(network)
            } else {
                null
            }
            update(network, link)
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
            dispatch { if (network == currentNetwork) update(network, linkProperties) }

        override fun onLost(network: Network) = dispatch {
            if (network == currentNetwork) update(null, null)
        }
    }

    private val request = NetworkRequest.Builder().apply {
        addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
        addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        if (Build.VERSION.SDK_INT == 23) {  // workarounds for OEM bugs
            removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            removeCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        }
    }.build()
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Unfortunately registerDefaultNetworkCallback is going to return VPN interface since Android P DP1:
     * https://android.googlesource.com/platform/frameworks/base/+/dda156ab0c5d66ad82bdcf76cda07cbc0a9c8a2e
     *
     * This makes doing a requestNetwork with REQUEST necessary so that we don't get ALL possible networks that
     * satisfies default network capabilities but only THE default network. Unfortunately, we need to have
     * android.permission.CHANGE_NETWORK_STATE to be able to call requestNetwork.
     *
     * Source: https://android.googlesource.com/platform/frameworks/base/+/2df4c7d/services/core/java/com/android/server/ConnectivityService.java#887
     */
    private fun register() {
        val registration = Callback()
        try {
            when (Build.VERSION.SDK_INT) {
                in 31..Int.MAX_VALUE -> @TargetApi(31) {
                    SagerNet.connectivity.registerBestMatchingNetworkCallback(
                        request, registration, mainHandler
                    )
                }
                in 28 until 31 -> @TargetApi(28) {  // we want REQUEST here instead of LISTEN
                    SagerNet.connectivity.requestNetwork(request, registration, mainHandler)
                }
                in 26 until 28 -> @TargetApi(26) {
                    SagerNet.connectivity.registerDefaultNetworkCallback(registration, mainHandler)
                }
                in 24 until 26 -> @TargetApi(24) {
                    SagerNet.connectivity.registerDefaultNetworkCallback(registration)
                }
                else -> {
                    SagerNet.connectivity.requestNetwork(request, registration)
                    // known bug on API 23: https://stackoverflow.com/a/33509180/2245107
                }
            }
            callback = registration
        } catch (e: Exception) {
            Logs.w(e)
        }
    }
}
