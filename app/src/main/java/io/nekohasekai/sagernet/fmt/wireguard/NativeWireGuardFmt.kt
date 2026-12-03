package io.nekohasekai.sagernet.fmt.wireguard

import io.nekohasekai.sagernet.ktx.unwrapIPV6Host
import moe.matsuri.nb4a.SingBoxOptions
import java.util.Locale

// Names used in exported .conf files and their amneziawg-go UAPI equivalents.
internal val amneziaParameters = mapOf(
    "Jc" to "jc", "Jmin" to "jmin", "Jmax" to "jmax",
    "S1" to "s1", "S2" to "s2", "S3" to "s3", "S4" to "s4",
    "H1" to "h1", "H2" to "h2", "H3" to "h3", "H4" to "h4",
    "I1" to "i1", "I2" to "i2", "I3" to "i3", "I4" to "i4", "I5" to "i5",
    "HeaderProtectionKey" to "header_protection_key",
    "ContentPaddingAddition" to "content_padding_addition",
    "RekeyAfterTime" to "rekey_after_time",
    "RekeyTimeout" to "rekey_timeout",
    "RejectAfterTime" to "reject_after_time",
    "KeepaliveTimeout" to "keepalive_timeout",
    "MaxHandshakeAttempts" to "max_handshake_attempts",
    "RandomTrailers" to "random_trailers",
    "DisableCookies" to "disable_cookies",
)

private val amneziaFieldNames = amneziaParameters.keys.map { it.lowercase(Locale.ROOT) }.toSet()
private const val MAX_CONFIG_SIZE = 256 * 1024

fun hasAmneziaWireGuardFields(text: String): Boolean = text.lineSequence().any { line ->
    line.indexOf('=') >= 0 && line.substringBefore('=').trim().lowercase(Locale.ROOT) in amneziaFieldNames
}

internal class NativeWireGuardConfig(
    val endpoint: SingBoxOptions.Endpoint_WireGuardOptions,
    val amnezia: Boolean,
)

internal fun parseNativeWireGuard(text: String, forceAmnezia: Boolean = false): NativeWireGuardConfig {
    require(text.length <= MAX_CONFIG_SIZE) { "WireGuard configuration is too large" }
    val interfaceFields = linkedMapOf<String, String>()
    val peers = mutableListOf<Map<String, String>>()
    var section: MutableMap<String, String>? = null
    var hasInterface = false
    val listFields = setOf("address", "allowedips", "dns")
    for (rawLine in text.trimStart('\uFEFF').lineSequence()) {
        val line = rawLine.substringBefore('#').trim()
        if (line.isEmpty()) continue
        when (line.lowercase(Locale.ROOT)) {
            "[interface]" -> {
                require(!hasInterface) { "Duplicate [Interface] section" }
                hasInterface = true
                section = interfaceFields
            }
            "[peer]" -> section = linkedMapOf<String, String>().also { peers.add(it) }
            else -> {
                val fields = requireNotNull(section) { "Missing WireGuard section" }
                val separator = line.indexOf('=')
                require(separator > 0) { "Invalid WireGuard configuration line" }
                val key = line.substring(0, separator).trim().lowercase(Locale.ROOT)
                val value = line.substring(separator + 1).trim()
                if (key in listFields && fields.containsKey(key)) {
                    fields[key] = "${fields.getValue(key)},$value"
                } else {
                    fields[key] = value
                }
            }
        }
    }

    val address = interfaceFields.requiredList("address")
    val privateKey = interfaceFields.required("privatekey")
    require(peers.isNotEmpty()) { "WireGuard configuration has no peers" }
    val parameters = amneziaParameters.mapNotNull { (name, uapiName) ->
        interfaceFields[name.lowercase(Locale.ROOT)]?.takeIf { it.isNotBlank() }?.let { uapiName to it }
    }.toMap()
    val amnezia = forceAmnezia || interfaceFields.keys.any { it in amneziaFieldNames }
    val endpoint = SingBoxOptions.Endpoint_WireGuardOptions().apply {
        type = if (amnezia) "amneziawg" else "wireguard"
        this.address = address
        private_key = privateKey
        mtu = interfaceFields.number("mtu", 68..65535)
        listen_port = interfaceFields.number("listenport", 0..65535)
        this.peers = peers.map { peer ->
            val remote = peer.required("endpoint")
            val host = remote.substringBeforeLast(':', "").unwrapIPV6Host()
            val port = remote.substringAfterLast(':', "").toIntOrNull()
            require(host.isNotBlank() && port != null && port in 1..65535) { "Invalid WireGuard peer endpoint" }
            SingBoxOptions.WireGuardEndpointPeer().apply {
                this.address = host
                this.port = port
                public_key = peer.required("publickey")
                pre_shared_key = peer["presharedkey"]?.takeIf { it.isNotBlank() }
                allowed_ips = peer.requiredList("allowedips")
                persistent_keepalive_interval = peer.number("persistentkeepalive", 0..65535)
            }
        }
        if (parameters.isNotEmpty()) _hack_config_map["parameters"] = parameters
    }
    return NativeWireGuardConfig(endpoint, amnezia)
}

internal fun importNativeWireGuard(
    text: String,
    name: String = "",
    forceAmnezia: Boolean = false,
): WireGuardBean {
    val config = parseNativeWireGuard(text, forceAmnezia)
    return WireGuardBean().apply {
        nativeConfig = text.trim()
        amnezia = config.amnezia
        this.name = name
        serverAddress = config.endpoint.peers.first().address
        serverPort = config.endpoint.peers.first().port
        initializeDefaultValues()
    }
}

private fun Map<String, String>.required(key: String): String =
    requireNotNull(get(key)?.takeIf { it.isNotBlank() }) { "Missing WireGuard field: $key" }

private fun Map<String, String>.requiredList(key: String): List<String> =
    required(key).split(',').map(String::trim).also { values ->
        require(values.none(String::isEmpty)) { "Invalid WireGuard list: $key" }
    }

private fun Map<String, String>.number(key: String, range: IntRange): Int? =
    get(key)?.let {
        if (key == "persistentkeepalive" && it.equals("off", ignoreCase = true)) return 0
        requireNotNull(it.toIntOrNull()?.takeIf(range::contains)) { "Invalid WireGuard field: $key" }
    }
