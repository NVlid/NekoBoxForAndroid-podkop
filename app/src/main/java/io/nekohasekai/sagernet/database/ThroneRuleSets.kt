package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import java.io.IOException
import java.util.Locale
import java.util.regex.Pattern

internal object ThroneRuleSets {
    private val catalog by lazy {
        val entries = mutableMapOf(
            "throne-adblocksingbox" to
                "https://raw.githubusercontent.com/217heidai/adblockfilters/main/rules/adblocksingbox.srs",
        )
        try {
            val text = app.assets.open("sing-box/srslist.h").bufferedReader().use { it.readText() }
            val matcher = Pattern.compile("""\{\s*"([^"]+)"\s*,\s*"([^"]+)"\s*\}""").matcher(text)
            while (matcher.find()) {
                val name = checkNotNull(matcher.group(1)).lowercase(Locale.ROOT)
                if (name !in entries) entries[name] = checkNotNull(matcher.group(2))
            }
        } catch (e: IOException) {
            Logs.w("Could not read the bundled Throne rule-set catalog", e)
        }
        entries
    }

    fun urlOf(name: String): String? = catalog[name.lowercase(Locale.ROOT)]
}
