package moe.matsuri.nb4a

import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.SrsRuleSets
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ThroneRuleSets
import moe.matsuri.nb4a.SingBoxOptions.RuleSet
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

object SingBoxOptionsUtil {

    fun domainStrategy(tag: String): String {
        fun auto2(key: String, newS: String): String {
            return (DataStore.configurationStore.getString(key) ?: "").replace("auto", newS)
        }
        return when (tag) {
            "dns-remote" -> {
                auto2("domain_strategy_for_remote", "")
            }

            "dns-direct" -> {
                auto2("domain_strategy_for_direct", "")
            }

            // server
            else -> {
                auto2("domain_strategy_for_server", "prefer_ipv4")
            }
        }
    }

}

fun SingBoxOptions.DNSRule_DefaultOptions.makeSingBoxRule(list: List<String>) {
    rule_set = mutableListOf<String>()
    domain = mutableListOf<String>()
    domain_suffix = mutableListOf<String>()
    domain_regex = mutableListOf<String>()
    domain_keyword = mutableListOf<String>()
    list.forEach {
        if (it.startsWith(SrsRuleSets.PREFIX) || it.startsWith("geosite:")) {
            rule_set.plusAssign(it)
        } else if (it.startsWith("full:")) {
            domain.plusAssign(it.removePrefix("full:").lowercase())
        } else if (it.startsWith("domain:")) {
            domain_suffix.plusAssign(it.removePrefix("domain:").lowercase())
        } else if (it.startsWith("regexp:")) {
            domain_regex.plusAssign(it.removePrefix("regexp:").lowercase())
        } else if (it.startsWith("keyword:")) {
            domain_keyword.plusAssign(it.removePrefix("keyword:").lowercase())
        } else {
            domain_suffix.plusAssign(it.lowercase())
        }
    }
    rule_set?.removeIf { it.isNullOrBlank() }
    domain?.removeIf { it.isNullOrBlank() }
    domain_suffix?.removeIf { it.isNullOrBlank() }
    domain_regex?.removeIf { it.isNullOrBlank() }
    domain_keyword?.removeIf { it.isNullOrBlank() }
    if (rule_set?.isEmpty() == true) rule_set = null
    if (domain?.isEmpty() == true) domain = null
    if (domain_suffix?.isEmpty() == true) domain_suffix = null
    if (domain_regex?.isEmpty() == true) domain_regex = null
    if (domain_keyword?.isEmpty() == true) domain_keyword = null
}

fun SingBoxOptions.DNSRule_DefaultOptions.checkEmpty(): Boolean {
    if (rule_set?.isNotEmpty() == true) return false
    if (domain?.isNotEmpty() == true) return false
    if (domain_suffix?.isNotEmpty() == true) return false
    if (domain_regex?.isNotEmpty() == true) return false
    if (domain_keyword?.isNotEmpty() == true) return false
    if (user_id?.isNotEmpty() == true) return false
    return true
}

fun generateRuleSet(ruleSetString: List<String>, ruleSet: MutableList<RuleSet>) {
    ruleSetString.forEach {
        when {
            it.startsWith(SrsRuleSets.PREFIX) -> {
                val defaultAsset = SrsRuleSets.defaults.find { asset -> asset.tag == it }
                val name = it.removePrefix(SrsRuleSets.PREFIX)
                val configuredPath = defaultAsset?.fileName ?: ThroneRuleSets.urlOf(name) ?: name
                val remote = configuredPath.toHttpUrlOrNull()?.takeIf {
                    it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.encodedPath.endsWith(".srs")
                }
                if (remote != null) {
                    ruleSet.add(RuleSet().apply {
                        tag = it
                        type = "remote"
                        format = "binary"
                        url = remote.toString()
                        _hack_config_map["http_client"] = mapOf("detour" to "proxy")
                    })
                    return@forEach
                }
                val configuredFile = File(configuredPath)
                val localFile = if (configuredFile.isAbsolute) {
                    configuredFile
                } else {
                    File(SagerNet.application.externalAssets, configuredPath)
                }
                val useLocalFile = defaultAsset == null || localFile.isFile
                ruleSet.add(RuleSet().apply {
                    tag = it
                    format = "binary"
                    if (useLocalFile) {
                        type = "local"
                        path = localFile.absolutePath
                    } else {
                        type = "remote"
                        url = checkNotNull(defaultAsset).url
                        _hack_config_map["http_client"] = mapOf("detour" to "proxy")
                    }
                })
            }

            it.startsWith("geoip:") || it.startsWith("geosite:") -> {
                val (kind, code) = it.split(':', limit = 2)
                val assets = SagerNet.application.externalAssets
                val name = "$kind-$code"
                val localSrs = File(assets, "$name.srs")
                val catalogUrl = ThroneRuleSets.urlOf(name)
                ruleSet.add(RuleSet().apply {
                    tag = it
                    format = "binary"
                    if (code.matches(legacyRuleSetCode) && localSrs.isFile) {
                        type = "local"
                        path = localSrs.absolutePath
                    } else if (catalogUrl != null) {
                        type = "remote"
                        url = catalogUrl
                        _hack_config_map["http_client"] = mapOf("detour" to "proxy")
                    } else if (File(assets, "$kind.db").isFile || !code.matches(legacyRuleSetCode)) {
                        // Keep compatibility with databases already installed by the user.
                        type = "local"
                        path = it
                    } else {
                        type = "remote"
                        url = "https://raw.githubusercontent.com/SagerNet/sing-$kind/rule-set/$kind-$code.srs"
                        _hack_config_map["http_client"] = mapOf("detour" to "proxy")
                    }
                })
            }
        }
    }
}

private val legacyRuleSetCode = Regex("[A-Za-z0-9._@!+-]+")

fun SingBoxOptions.Rule_DefaultOptions.makeSingBoxRule(list: List<String>, isIP: Boolean) {
    if (isIP) {
        ip_cidr = mutableListOf<String>()
        rule_set = mutableListOf<String>()
    } else {
        rule_set = mutableListOf<String>()
        domain = mutableListOf<String>()
        domain_suffix = mutableListOf<String>()
        domain_regex = mutableListOf<String>()
        domain_keyword = mutableListOf<String>()
    }
    list.forEach {
        if (isIP) {
            if (it.startsWith(SrsRuleSets.PREFIX)) {
                rule_set.plusAssign(it)
            } else if (it.startsWith("geoip:")) {
                if (it == "geoip:private") {
                    ip_is_private = true
                } else {
                    rule_set.plusAssign(it)
                }
            } else {
                ip_cidr.plusAssign(it)
            }
            return@forEach
        }
        if (it.startsWith(SrsRuleSets.PREFIX) || it.startsWith("geosite:")) {
            rule_set.plusAssign(it)
        } else if (it.startsWith("full:")) {
            domain.plusAssign(it.removePrefix("full:").lowercase())
        } else if (it.startsWith("domain:")) {
            domain_suffix.plusAssign(it.removePrefix("domain:").lowercase())
        } else if (it.startsWith("regexp:")) {
            domain_regex.plusAssign(it.removePrefix("regexp:").lowercase())
        } else if (it.startsWith("keyword:")) {
            domain_keyword.plusAssign(it.removePrefix("keyword:").lowercase())
        } else {
            domain_suffix.plusAssign(it.lowercase())
        }
    }
    ip_cidr?.removeIf { it.isNullOrBlank() }
    rule_set?.removeIf { it.isNullOrBlank() }
    domain?.removeIf { it.isNullOrBlank() }
    domain_suffix?.removeIf { it.isNullOrBlank() }
    domain_regex?.removeIf { it.isNullOrBlank() }
    domain_keyword?.removeIf { it.isNullOrBlank() }
    if (ip_cidr?.isEmpty() == true) ip_cidr = null
    if (domain?.isEmpty() == true) domain = null
    if (domain_suffix?.isEmpty() == true) domain_suffix = null
    if (domain_regex?.isEmpty() == true) domain_regex = null
    if (domain_keyword?.isEmpty() == true) domain_keyword = null
}

fun SingBoxOptions.Rule_DefaultOptions.checkEmpty(): Boolean {
    if (ip_cidr?.isNotEmpty() == true) return false
    if (domain?.isNotEmpty() == true) return false
    if (rule_set?.isNotEmpty() == true) return false
    if (domain_suffix?.isNotEmpty() == true) return false
    if (domain_regex?.isNotEmpty() == true) return false
    if (domain_keyword?.isNotEmpty() == true) return false
    if (user_id?.isNotEmpty() == true) return false
    //
    if (port?.isNotEmpty() == true) return false
    if (port_range?.isNotEmpty() == true) return false
    if (source_ip_cidr?.isNotEmpty() == true) return false
    //
    if (!_hack_custom_config.isNullOrBlank()) return false
    return true
}
