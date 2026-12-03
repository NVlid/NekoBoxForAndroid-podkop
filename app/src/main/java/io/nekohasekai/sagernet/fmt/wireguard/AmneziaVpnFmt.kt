package io.nekohasekai.sagernet.fmt.wireguard

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.ktx.wrapIPV6Host
import okio.ByteString.Companion.decodeBase64
import java.nio.ByteBuffer
import java.util.zip.DataFormatException
import java.util.zip.Inflater

private const val MAX_EXPANDED_KEY = 1024 * 1024

internal fun parseAmneziaVpn(link: String): AbstractBean {
    val encoded = link.substringAfter("://", "")
    require(encoded.length in 1..MAX_EXPANDED_KEY) { "Invalid AmneziaVPN key size" }
    val compressed = requireNotNull(encoded.decodeBase64()?.toByteArray()) { "Invalid AmneziaVPN key" }
    require(compressed.size > Int.SIZE_BYTES) { "Invalid AmneziaVPN key" }

    // Qt qCompress writes the uncompressed size in big-endian order before zlib data.
    val length = ByteBuffer.wrap(compressed).int
    require(length in 1..MAX_EXPANDED_KEY) { "Unsupported AmneziaVPN key format or size" }
    val inflater = Inflater()
    val bytes = try {
        inflater.setInput(compressed, Int.SIZE_BYTES, compressed.size - Int.SIZE_BYTES)
        val result = ByteArray(length + 1)
        var offset = 0
        while (!inflater.finished() && offset < result.size) {
            val count = inflater.inflate(result, offset, result.size - offset)
            if (count == 0) break
            offset += count
        }
        require(offset == length && inflater.finished() && inflater.remaining == 0) {
            "Invalid compressed AmneziaVPN key"
        }
        result.copyOf(length)
    } catch (_: DataFormatException) {
        error("Unsupported AmneziaVPN key format")
    } finally {
        inflater.end()
    }

    val exported = amneziaJson(bytes.toString(Charsets.UTF_8))
    require(exported.text("userName").isEmpty() && exported.text("password").isEmpty()) {
        "Import an AmneziaVPN guest key, not a server administration key"
    }
    val defaultContainer = exported.text("defaultContainer")
    val containers = exported.arr("containers")?.toList().orEmpty().filter { it.isJsonObject }.map { it.asJsonObject }
    val container = requireNotNull(
        if (defaultContainer.isBlank()) containers.singleOrNull()
        else containers.firstOrNull { it.text("container") == defaultContainer }
    ) { "Expected a self-hosted AmneziaVPN guest key" }

    val protocolName = listOf("awg", "wireguard", "xray").firstOrNull { container.obj(it) != null }
        ?: error("Unsupported AmneziaVPN guest protocol")
    val protocol = container.obj(protocolName)!!
    val lastConfig = protocol.obj("last_config") ?: amneziaJson(protocol.text("last_config"))
    val name = exported.text("description")
    if (protocolName == "xray") {
        val native = lastConfig.text("config").takeIf { it.isNotBlank() }?.let(::amneziaJson) ?: lastConfig
        return importAmneziaVless(native, name)
    }

    val isAwg = protocolName == "awg"
    val native = lastConfig.text("config").ifBlank { wireGuardConfig(exported, protocol, lastConfig, isAwg) }
    return importNativeWireGuard(native, name, forceAmnezia = isAwg)
}

private fun wireGuardConfig(
    exported: JsonObject,
    protocol: JsonObject,
    client: JsonObject,
    isAwg: Boolean,
): String = buildString {
    fun field(key: String, value: String) {
        require(value.none { it == '\n' || it == '\r' }) { "Invalid AmneziaVPN field: $key" }
        if (value.isNotBlank()) appendLine("$key = $value")
    }

    appendLine("[Interface]")
    field("PrivateKey", client.text("client_priv_key"))
    val clientAddresses = client.text("client_ip").split(',').map(String::trim).filter(String::isNotEmpty)
    field("Address", clientAddresses.joinToString(", ") {
        if ('/' in it) it else "$it/${if (':' in it) 128 else 32}"
    })
    field("MTU", client.text("mtu"))
    if (isAwg) {
        for (parameter in amneziaParameters.keys) {
            field(parameter, client.text(parameter).ifBlank { protocol.text(parameter) })
        }
    }
    appendLine()
    appendLine("[Peer]")
    field("PublicKey", client.text("server_pub_key"))
    field("PresharedKey", client.text("psk_key"))
    val host = client.text("cascadeEndpoint").ifBlank {
        client.text("hostName").ifBlank { exported.text("hostName") }
    }
    val port = client.text("cascadePort").ifBlank { client.text("port").ifBlank { protocol.text("port") } }
    field("Endpoint", "${host.wrapIPV6Host()}:$port")
    val allowed = client.arr("allowed_ips")?.toList().orEmpty().filter { it.isJsonPrimitive }.map { it.asString }
    field("AllowedIPs", allowed.joinToString(", ").ifBlank { "0.0.0.0/0, ::/0" })
    field("PersistentKeepalive", client.text("persistent_keep_alive"))
}

private fun importAmneziaVless(config: JsonObject, name: String): VMessBean {
    val outbounds = config.arr("outbounds")?.toList().orEmpty().filter { it.isJsonObject }.map { it.asJsonObject }
    val outbound = requireNotNull(outbounds.singleOrNull { it.text("protocol") == "vless" }) {
        "Expected a standalone VLESS profile in the AmneziaVPN guest key"
    }
    require(outbound.obj("proxySettings") == null && outbounds.all {
        it === outbound || it.text("protocol") in setOf("freedom", "blackhole", "dns")
    }) { "AmneziaVPN Xray cascades are not supported" }
    val remote = requireNotNull(outbound.obj("settings")?.arr("vnext")?.singleOrNull()?.asJsonObject) {
        "Missing AmneziaVPN VLESS server"
    }
    val user = requireNotNull(remote.arr("users")?.singleOrNull()?.asJsonObject) {
        "Missing AmneziaVPN VLESS user"
    }
    val stream = outbound.obj("streamSettings") ?: JsonObject()
    require(stream.obj("sockopt")?.text("dialerProxy").isNullOrEmpty()) { "AmneziaVPN Xray cascades are not supported" }
    val transport = stream.text("network").ifBlank { "tcp" }
    val securityMode = stream.text("security").ifBlank { "none" }
    require(securityMode in setOf("none", "tls", "reality")) { "Unsupported AmneziaVPN VLESS security" }

    return VMessBean().apply {
        alterId = -1
        this.name = name
        serverAddress = remote.text("address").takeIf { it.isNotBlank() } ?: error("Missing VLESS address")
        serverPort = remote.text("port").toIntOrNull()?.takeIf { it in 1..65535 } ?: error("Invalid VLESS port")
        uuid = user.text("id").takeIf { it.isNotBlank() } ?: error("Missing VLESS user ID")
        encryption = user.text("flow")
        vlessEncryption = user.text("encryption")
        security = if (securityMode == "none") "none" else "tls"
        val tls = stream.obj(if (securityMode == "reality") "realitySettings" else "tlsSettings")
        sni = tls?.text("serverName").orEmpty()
        utlsFingerprint = tls?.text("fingerprint").orEmpty()
        alpn = tls?.arr("alpn")?.toList().orEmpty().joinToString(",") { it.asString }
        if (securityMode == "reality") {
            realityPubKey = tls?.text("publicKey").orEmpty().ifBlank { tls?.text("password").orEmpty() }
            require(realityPubKey.isNotEmpty()) { "Missing VLESS Reality public key" }
            realityShortId = tls?.text("shortId").orEmpty()
        }
        type = when (transport) {
            "tcp", "raw" -> "tcp"
            "xhttp", "splithttp" -> "xhttp"
            "ws", "grpc", "httpupgrade" -> transport
            else -> error("Unsupported AmneziaVPN VLESS transport")
        }
        val settings = stream.obj("${transport}Settings") ?: stream.obj("${type}Settings")
        host = settings?.text("host").orEmpty().ifBlank { settings?.obj("headers")?.text("Host").orEmpty() }
        path = settings?.text(if (type == "grpc") "serviceName" else "path").orEmpty()
        xhttpMode = settings?.text("mode").orEmpty()
        xhttpExtra = settings?.obj("extra")?.toString().orEmpty()
        initializeDefaultValues()
    }
}

private fun amneziaJson(text: String): JsonObject {
    require(text.isNotBlank()) { "AmneziaVPN export has no guest configuration" }
    try {
        val value = JsonParser.parseString(text)
        require(value.isJsonObject) { "Invalid AmneziaVPN configuration" }
        return value.asJsonObject
    } catch (_: JsonParseException) {
        error("Invalid AmneziaVPN configuration")
    }
}

private fun JsonObject.text(key: String): String =
    get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()

private fun JsonObject.obj(key: String): JsonObject? =
    get(key)?.takeIf { it.isJsonObject }?.asJsonObject

private fun JsonObject.arr(key: String): JsonArray? =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray
