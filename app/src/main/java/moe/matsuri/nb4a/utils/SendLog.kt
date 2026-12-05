package moe.matsuri.nb4a.utils

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.utils.CrashHandler
import libcore.Libcore
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException

object SendLog {
    private val url = Regex("""[a-z][a-z0-9+.-]*://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val credential = Regex(
        """("?(?:[\w-]*password|passphrase|private[_-]?key|uuid|token|secret|authorization)"?\s*[:=]\s*)(?:"(?:\\.|[^"\\])*"|'[^']*'|[^\s,;}\]]+)""",
        RegexOption.IGNORE_CASE,
    )

    fun sendLog(context: Context, title: String) {
        val logFile = File.createTempFile(
            "$title ",
            ".log",
            File(app.cacheDir, "log").also { it.mkdirs() })

        val diagnostics = try {
            getNekoLog(0)
        } catch (e: IOException) {
            e.stackTraceToString()
        }
            .replace(url, "<URL>")
            .replace(credential) { "${it.groupValues[1]}<redacted>" }
        logFile.writeText(CrashHandler.buildReportHeader() + "\nNekoBox log:\n\n" + diagnostics)

        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/x-log")
                    .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(
                        Intent.EXTRA_STREAM, FileProvider.getUriForFile(
                            context, BuildConfig.APPLICATION_ID + ".cache", logFile
                        )
                    ), context.getString(R.string.abc_shareactionprovider_share_with)
            )
        )
    }

    fun getNekoLog(max: Int): String {
        val file = File(SagerNet.application.cacheDir, Libcore.nekoLogName())
        val stream = try {
            FileInputStream(file)
        } catch (e: FileNotFoundException) {
            if (!file.exists()) return ""
            throw e
        }
        return stream.use {
            val offset = if (max > 0) (it.channel.size() - max).coerceAtLeast(0) else 0
            it.channel.position(offset)
            val text = it.readBytes().toString(Charsets.UTF_8)
            if (offset > 0) text.substringAfter('\n', text) else text
        }
    }
}
