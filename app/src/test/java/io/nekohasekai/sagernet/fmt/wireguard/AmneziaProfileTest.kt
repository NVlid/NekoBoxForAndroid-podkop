package io.nekohasekai.sagernet.fmt.wireguard

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.DeflaterOutputStream

class AmneziaProfileTest {
    private val native = """
        [Interface]
        Address = 10.1.0.2/32, fd00::2/128
        PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
        S4 = 16
        H1 = 10-19
        HeaderProtectionKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAE=

        [Peer]
        PublicKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAI=
        Endpoint = [2001:db8::1]:51820
        AllowedIPs = 192.0.2.0/24
        AllowedIPs = 2001:db8::/32
        PersistentKeepalive = 25
    """.trimIndent()

    @Test fun awgUsesNativeEndpointAndRoundTripsInExistingColumn() {
        val bean = importNativeWireGuard(native)
        val proxy = ProxyEntity().putBean(bean)
        assertEquals(ProxyEntity.TYPE_AMNEZIAWG, proxy.type)
        assertFalse(proxy.needExternal())
        val copy = ProxyEntity(type = proxy.type).apply {
            putByteArray(KryoConverters.serialize(bean))
        }.requireBean() as WireGuardBean
        assertEquals(bean, copy)
        val endpoint = buildSingBoxEndpointWireguardBean(copy)
        assertEquals("amneziawg", endpoint.type)
        assertEquals("2001:db8::1", endpoint.peers.single().address)
        assertEquals(listOf("192.0.2.0/24", "2001:db8::/32"), endpoint.peers.single().allowed_ips)
        assertEquals(25, endpoint.peers.single().persistent_keepalive_interval.toInt())
        val parameters = endpoint.asMap()["parameters"] as Map<*, *>
        assertEquals("10-19", parameters["h1"])
        assertTrue(parameters.containsKey("header_protection_key"))
        assertFalse(copy.toString().contains("PrivateKey"))
    }

    @Test fun ordinaryWireGuardStillUsesOriginalSerialization() {
        val bean = WireGuardBean().apply { initializeDefaultValues() }
        val wireFormat = KryoConverters.serialize(bean)
        val copy = KryoConverters.wireguardDeserialize(wireFormat)
        assertArrayEquals(wireFormat, KryoConverters.serialize(copy))
        assertNull(copy.nativeConfig)
        assertEquals(ProxyEntity.TYPE_WG, ProxyEntity().putBean(copy).type)
        assertEquals("wireguard", buildSingBoxEndpointWireguardBean(copy).type)
    }

    @Test fun decodesQtCompressedSelfHostedGuestKey() {
        val lastConfig = JsonObject().apply { addProperty("config", native) }
        val imported = parseAmneziaVpn(guestKey("awg", lastConfig)) as WireGuardBean
        assertEquals("Guest", imported.name)
        assertTrue(imported.amnezia)
        assertEquals(native, imported.nativeConfig)
    }

    @Test fun importsStandaloneVlessReality() {
        val config = com.google.gson.JsonParser.parseString(
            """{"outbounds":[{"protocol":"vless","settings":{"vnext":[{"address":"example.test","port":443,
               "users":[{"id":"00000000-0000-0000-0000-000000000001","flow":"xtls-rprx-vision"}]}]},
               "streamSettings":{"network":"raw","security":"reality","realitySettings":{
               "serverName":"example.org","password":"server-public-key","shortId":"aabb"}}}]}"""
        ).asJsonObject
        val imported = parseAmneziaVpn(guestKey("xray", config)) as VMessBean
        assertEquals("example.test", imported.serverAddress)
        assertEquals("server-public-key", imported.realityPubKey)
        assertEquals("xtls-rprx-vision", imported.encryption)
        assertEquals("tcp", imported.type)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsFullAccessKey() {
        parseAmneziaVpn(guestKey("awg", JsonObject(), isAdmin = true))
    }

    private fun guestKey(protocol: String, config: JsonObject, isAdmin: Boolean = false): String {
        val containerName = "amnezia-$protocol"
        val json = JsonObject().apply {
            addProperty("description", "Guest")
            addProperty("defaultContainer", containerName)
            if (isAdmin) addProperty("userName", "root")
            add("containers", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("container", containerName)
                    add(protocol, JsonObject().apply { addProperty("last_config", config.toString()) })
                })
            })
        }
        val bytes = json.toString().toByteArray()
        val output = ByteArrayOutputStream()
        DataOutputStream(output).writeInt(bytes.size)
        DeflaterOutputStream(output).use { it.write(bytes) }
        return "vpn://" + output.toByteArray().toByteString().base64Url().trimEnd('=')
    }
}
