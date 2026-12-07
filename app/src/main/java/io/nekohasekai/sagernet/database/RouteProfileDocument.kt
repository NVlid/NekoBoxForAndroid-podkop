package io.nekohasekai.sagernet.database

import android.util.Base64
import io.nekohasekai.sagernet.SrsRuleSets
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.TimeUnit

/** Portable NekoBox profiles and the structured Throne interchange format. */
internal object RouteProfileDocument {
    private const val NEKO_KIND = "nekobox-route-profile"
    private const val THRONE_KIND = "throne-route-profile"
    private const val THRONE_LINK = "throne://route/"
    private const val THRONE_REMOTE_LINK = "throne://remoteroute/"
    private const val NEKO_LINK = "sn://route/"
    private const val CATALOG_LIST = "https://api.github.com/repos/throneproj/routeprofiles/contents/?ref=profile"
    private const val CATALOG_RAW = "https://raw.githubusercontent.com/throneproj/routeprofiles/profile/"
    private const val MAX_BYTES = 1024 * 1024L
    private val client = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()

    data class Document(val profile: RouteProfile, val rules: List<RuleEntity>)
    data class RemoteEntry(val name: String, val url: String)

    fun download(url: String): Document {
        val parsed = requireNotNull(url.toHttpUrlOrNull()) { "Expected an HTTP(S) URL" }
        require(parsed.username.isEmpty() && parsed.password.isEmpty()) { "Credentials in route URLs are unsupported" }
        val source = parsed.newBuilder().fragment(null).build().toString()
        val document = decode(fetch(source))
        val name = document.profile.name.ifBlank { parsed.fragment ?: parsed.pathSegments.last().removeSuffix(".json") }
        return document.copy(profile = document.profile.copy(name = name, sourceUrl = source))
    }

    fun countries(): List<String> {
        val list = JSONArray(fetch(CATALOG_LIST))
        return (0 until list.length()).mapNotNull {
            val name = list.getJSONObject(it).getString("name")
            name.takeIf { it.matches(Regex("Profile_[A-Za-z0-9_]+")) }?.removePrefix("Profile_")
        }.sorted()
    }

    fun catalog(country: String): List<RemoteEntry> {
        require(country.matches(Regex("[A-Za-z0-9_]+")))
        val entries = remoteEntries(fetch("${CATALOG_RAW}Profile_$country"))
        requireNotNull(entries) { "Invalid routing profile catalog" }
        return entries.filter { it.url.startsWith(CATALOG_RAW) }
    }

    /** Adapted from RouteShare.fromRemoteRoutesLink in ThroneForAndroid. */
    fun remoteEntries(text: String): List<RemoteEntry>? {
        val input = text.trim()
        if (!input.startsWith(THRONE_REMOTE_LINK, ignoreCase = true)) return null
        require(input.length <= MAX_BYTES * 2) { "Routing profile link is too large" }
        val payload = input.drop(THRONE_REMOTE_LINK.length).replace('-', '+').replace('_', '/')
        return Base64.decode(payload, Base64.DEFAULT).decodeToString()
            .lineSequence()
            .mapNotNull { it.trim().toHttpUrlOrNull() }
            .filter { it.username.isEmpty() && it.password.isEmpty() }
            .map { RemoteEntry(it.fragment?.takeIf(String::isNotBlank) ?: it.host, it.toString()) }
            .distinctBy { it.url }
            .toList()
    }

    private fun fetch(url: String): String =
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            require(response.isSuccessful) { "HTTP ${response.code}" }
            val source = checkNotNull(response.body).source()
            require(!source.request(MAX_BYTES + 1)) { "Routing profile is too large" }
            source.readUtf8()
        }

    fun encode(profile: RouteProfile, rules: List<RuleEntity>): String = with(RouteProfiles) {
        val proxies by lazy { SagerDatabase.proxyDao.getAll() }
        val groupNames by lazy { SagerDatabase.groupDao.allGroups().associate { it.id to it.name.orEmpty() } }
        profile.copy(sourceUrl = null, autoUpdate = false).toJson().apply {
            put("kind", NEKO_KIND)
            put("v", 2)
            put("defaultRoute", profile.defaultRoute ?: DataStore.defaultRoute)
            put("rules", JSONArray().apply {
                for (rule in rules) put(JSONObject().apply {
                    put("name", rule.name)
                    put("enabled", rule.enabled)
                    put("config", rule.config)
                    put("domain", rule.domains)
                    put("ip", rule.ip)
                    put("port", rule.port)
                    put("sourcePort", rule.sourcePort)
                    put("network", rule.network)
                    put("source", rule.source)
                    put("protocol", rule.protocol)
                    put("packages", JSONArray(rule.packages.toList()))
                    put("outbound", when (rule.outbound) {
                        0L -> "proxy"
                        -1L -> "direct"
                        -2L -> "block"
                        else -> {
                            val proxy = checkNotNull(proxies.find { it.id == rule.outbound }) {
                                "Missing outbound for ${rule.displayName()}"
                            }
                            val name = proxy.displayName()
                            val matches = proxies.filter { it.displayName() == name }
                            JSONObject().put("name", name).apply {
                                if (matches.size > 1) {
                                    val group = groupNames[proxy.groupId].orEmpty()
                                    check(matches.count { groupNames[it.groupId].orEmpty() == group } == 1) {
                                        "Ambiguous outbound for ${rule.displayName()}: $name"
                                    }
                                    put("group", group)
                                }
                            }
                        }
                    })
                })
            })
        }.toString(2)
    }

    fun shareLink(json: String): String =
        NEKO_LINK + Base64.encodeToString(json.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    fun decode(text: String): Document {
        val trimmed = text.trim()
        require(trimmed.length <= MAX_BYTES * 2) { "Routing profile is too large" }
        val json = when {
            trimmed.startsWith(THRONE_LINK, true) ->
                Base64.decode(trimmed.drop(THRONE_LINK.length), Base64.URL_SAFE).decodeToString()
            trimmed.startsWith(NEKO_LINK, true) ->
                Base64.decode(trimmed.drop(NEKO_LINK.length), Base64.URL_SAFE).decodeToString()
            else -> trimmed
        }
        val root = JSONTokener(json).nextValue()
        val outboundIds by lazy { SagerDatabase.proxyDao.getAll().groupBy { it.displayName() } }
        val groupNames by lazy { SagerDatabase.groupDao.allGroups().associate { it.id to it.name.orEmpty() } }
        fun proxyId(name: String, group: String? = null): Long {
            val matches = outboundIds[name].orEmpty().filter {
                group == null || groupNames[it.groupId].orEmpty() == group
            }
            return requireNotNull(matches.singleOrNull()) { "Missing or ambiguous outbound: $name" }.id
        }
        fun namedOutbound(name: String): Long = when (name) {
            "proxy", "" -> 0
            "direct" -> -1
            "block" -> -2
            "warp-bypass" -> error("WARP bypass is not available in this app")
            else -> proxyId(name)
        }
        return when {
            root is JSONArray -> Document(
                RouteProfile(name = "", defaultRoute = "proxy"),
                root.mapRules { throneRule(it, ::namedOutbound) },
            )
            root is JSONObject && root.optString("kind") == THRONE_KIND -> {
                require(!root.optBoolean("raw") && (root.optJSONArray("endpoints")?.length() ?: 0) == 0) {
                    "Raw routes and endpoint profiles are unsupported"
                }
                val final = root.optString("default_outbound", "proxy")
                require(final in setOf("proxy", "direct")) { "Unsupported default route: $final" }
                val dns = root.optJSONObject("dns")
                Document(
                    RouteProfile(
                        name = root.optString("name"),
                        defaultRoute = final,
                        remoteDns = dns?.optString("remote_dns")?.takeIf(String::isNotBlank),
                        directDns = dns?.optString("direct_dns")?.takeIf(String::isNotBlank),
                    ),
                    root.getJSONArray("rules").mapRules { throneRule(it, ::namedOutbound) },
                )
            }
            root is JSONObject && root.optString("kind") == NEKO_KIND && root.optInt("v") in 1..2 ->
                Document(
                    RouteProfiles.profileFromJson(root).copy(sourceUrl = null, autoUpdate = false),
                    root.getJSONArray("rules").mapRules {
                        RuleEntity(
                            name = it.optString("name"),
                            enabled = it.optBoolean("enabled", true),
                            config = it.optString("config"),
                            domains = it.optString("domain"),
                            ip = it.optString("ip"),
                            port = it.optString("port"),
                            sourcePort = it.optString("sourcePort"),
                            network = it.optString("network"),
                            source = it.optString("source"),
                            protocol = it.optString("protocol"),
                            outbound = if (root.optInt("v") == 1) {
                                namedOutbound(it.optString("outbound"))
                            } else when (val value = it.get("outbound")) {
                                "proxy" -> 0
                                "direct" -> -1
                                "block" -> -2
                                is JSONObject -> proxyId(
                                    value.getString("name"),
                                    if (value.has("group")) value.getString("group") else null,
                                )
                                else -> error("Invalid outbound")
                            },
                            packages = it.values("packages").toSet(),
                        )
                    },
                )
            else -> error("Unsupported routing profile format")
        }
    }

    private val throneFields = setOf(
        "name", "type", "disabled", "outbound", "action", "domain", "domain_suffix", "domain_keyword",
        "domain_regex", "ip_cidr", "ip_is_private", "rule_set", "geoip", "geosite", "port", "port_range",
        "source_port", "source_port_range", "source_ip_cidr", "protocol", "network", "package_name",
    )

    private fun throneRule(rule: JSONObject, namedOutbound: (String) -> Long): RuleEntity? {
        val unknown = rule.keys().asSequence().filterNot(throneFields::contains).toList()
        require(unknown.isEmpty()) { "Unsupported rule fields: ${unknown.joinToString()}" }
        val action = rule.optString("action", "route")
        if (action == "hijack-dns" &&
            rule.keys().asSequence().all { it in setOf("action", "protocol", "name", "type", "disabled") } &&
            rule.values("protocol") == listOf("dns")
        ) return null // ConfigBuilder already installs this rule ahead of the profile.
        require(action in setOf("route", "reject")) { "Unsupported routing action: $action" }
        val ruleSets = rule.values("rule_set").map { tag ->
            when {
                tag.startsWith("geosite:") || tag.startsWith("geoip:") -> tag
                tag.startsWith("geosite-") -> "geosite:${tag.removePrefix("geosite-")}"
                tag.startsWith("geoip-") -> "geoip:${tag.removePrefix("geoip-")}"
                SrsRuleSets.defaults.any { it.tag == SrsRuleSets.PREFIX + tag } -> SrsRuleSets.PREFIX + tag
                ThroneRuleSets.urlOf(tag) != null -> SrsRuleSets.PREFIX + tag
                tag.toHttpUrlOrNull()?.let { it.isHttps && it.encodedPath.endsWith(".srs") } == true -> SrsRuleSets.PREFIX + tag
                else -> error("Unrecognized rule set: $tag")
            }
        } + rule.values("geosite").map { "geosite:${it.removePrefix("geosite:")}" } +
            rule.values("geoip").map { "geoip:${it.removePrefix("geoip:")}" }
        val networks = rule.values("network")
        require(networks.size <= 1) { "Multiple networks in one rule are unsupported" }
        val (ipRuleSets, domainRuleSets) = ruleSets.partition {
            it.startsWith("geoip:") || it == SrsRuleSets.RU_BLOCKED_GEOIP
        }
        val type = rule.optString("type", "custom")
        val fixedOutbound = when (type) {
            "custom" -> null
            "simple_address_proxy" -> 0L
            "simple_address_bypass" -> -1L
            "simple_address_block" -> -2L
            else -> error("Unsupported rule type: $type")
        }
        val outbound = fixedOutbound ?: if (action == "reject") -2L else when (val value = rule.opt("outbound")) {
            null -> namedOutbound("")
            is String -> namedOutbound(value)
            is Number -> when (value.toLong()) {
                -1L -> 0
                -2L -> -1
                -3L -> -2
                else -> error("Unrecognized outbound: $value")
            }
            else -> error("Invalid outbound")
        }
        return RuleEntity(
            name = rule.optString("name"),
            enabled = !rule.optBoolean("disabled"),
            domains = (
                rule.values("domain").map { "full:$it" } +
                    rule.values("domain_suffix").map { "domain:$it" } +
                    rule.values("domain_keyword").map { "keyword:$it" } +
                    rule.values("domain_regex").map { "regexp:$it" } +
                    domainRuleSets
                ).joinToString("\n"),
            ip = (rule.values("ip_cidr") + ipRuleSets +
                listOfNotNull("geoip:private".takeIf { rule.optBoolean("ip_is_private") })).joinToString("\n"),
            port = (rule.values("port") + rule.values("port_range")).joinToString("\n"),
            sourcePort = (rule.values("source_port") + rule.values("source_port_range")).joinToString("\n"),
            source = rule.values("source_ip_cidr").joinToString("\n"),
            network = networks.firstOrNull().orEmpty(),
            protocol = rule.values("protocol").joinToString("\n"),
            outbound = outbound,
            packages = rule.values("package_name").toSet(),
        )
    }

    private fun JSONArray.mapRules(read: (JSONObject) -> RuleEntity?): List<RuleEntity> =
        (0 until length()).mapNotNull { index ->
            try {
                read(getJSONObject(index))
            } catch (e: Exception) {
                throw IllegalArgumentException("#${index + 1}: ${e.message}", e)
            }
        }

    private fun JSONObject.values(key: String): List<String> {
        fun scalar(value: Any): String {
            require(value is String || value is Number) { "Invalid value for $key" }
            return value.toString().also {
                require(it.isNotBlank() && '\n' !in it && '\r' !in it && ',' !in it) {
                    "Unsupported list value for $key"
                }
            }
        }
        return when (val value = opt(key)) {
            null -> emptyList()
            is JSONArray -> (0 until value.length()).map { scalar(value.get(it)) }
            else -> listOf(scalar(value))
        }
    }
}
