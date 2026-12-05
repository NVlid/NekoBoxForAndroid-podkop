package io.nekohasekai.sagernet.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.style.ForegroundColorSpan
import android.view.MenuItem
import android.view.View
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutLogcatBinding
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.snackbar
import io.nekohasekai.sagernet.widget.ListListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libcore.Libcore
import moe.matsuri.nb4a.utils.SendLog
import java.io.IOException

class LogcatFragment : ToolbarFragment(R.layout.layout_logcat),
    Toolbar.OnMenuItemClickListener {

    private val refresh = Channel<Unit>(Channel.CONFLATED)

    @SuppressLint("RestrictedApi", "WrongConstant")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        toolbar.setTitle(R.string.menu_log)

        toolbar.inflateMenu(R.menu.logcat_menu)
        toolbar.setOnMenuItemClickListener(this)

        val binding = LayoutLogcatBinding.bind(view)

        if (Build.VERSION.SDK_INT >= 23) {
            binding.textview.breakStrategy = 0 // simple
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.root, ListListener)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var previous: String? = null
                while (isActive) {
                    val emptyText = getString(
                        if (DataStore.logLevel == 0) R.string.logcat_disabled else R.string.logcat_empty
                    )
                    val text = withContext(Dispatchers.IO) {
                        try {
                            SendLog.getNekoLog(50 * 1024).ifEmpty { emptyText }
                        } catch (e: IOException) {
                            e.readableMessage
                        }
                    }
                    if (text != previous) {
                        showLog(binding, text)
                        previous = text
                    }
                    withTimeoutOrNull(1000) { refresh.receive() }
                }
            }
        }
    }

    private fun getColorForLine(line: String): ForegroundColorSpan {
        var color = ForegroundColorSpan(Color.GRAY)
        when {
            line.contains("INFO[") || line.contains(" [Info]") -> {
                color = ForegroundColorSpan((0xFF86C166).toInt())
            }

            line.contains("ERROR[") || line.contains(" [Error]") -> {
                color = ForegroundColorSpan(Color.RED)
            }

            line.contains("WARN[") || line.contains(" [Warning]") -> {
                color = ForegroundColorSpan(Color.RED)
            }
        }
        return color
    }

    private fun showLog(binding: LayoutLogcatBinding, text: String) {
        val scrollToEnd = !binding.scroolview.canScrollVertically(1)
        val span = SpannableString(text)
        var offset = 0
        for (line in text.splitToSequence('\n')) {
            if (line.isNotEmpty()) {
                span.setSpan(getColorForLine(line), offset, offset + line.length, SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            offset += line.length + 1
        }
        binding.textview.text = span
        if (scrollToEnd) {
            binding.scroolview.doOnLayout {
                binding.scroolview.scrollTo(0, binding.textview.height)
            }
        }
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_clear_logcat -> {
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { Libcore.nekoLogClear() }
                    refresh.trySend(Unit)
                }
            }

            R.id.action_send_logcat -> {
                val context = requireContext()
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) { SendLog.sendLog(context, "NB4A") }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        snackbar(e.readableMessage).show()
                    }
                }
            }

            R.id.action_refresh -> {
                refresh.trySend(Unit)
            }
        }
        return true
    }

}
