package io.nekohasekai.sagernet.ui

import android.content.Context
import android.text.format.Formatter
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.SubscriptionBean
import java.text.DateFormat
import java.util.Date

internal data class SubscriptionSummary(
    val used: Long?,
    val remaining: Long?,
    val expiresAt: Long?,
) {
    val percentUsed: Int?
        get() {
            val used = used?.toDouble() ?: return null
            val remaining = remaining?.toDouble() ?: return null
            val total = used + remaining
            return if (total > 0) (used * 100 / total).toInt() else null
        }

    fun text(context: Context): String = buildList {
        used?.let { used ->
            val formatted = Formatter.formatFileSize(context, used)
            add(
                remaining?.let {
                    context.getString(R.string.subscription_traffic, formatted, Formatter.formatFileSize(context, it))
                } ?: context.getString(R.string.subscription_used, formatted)
            )
        }
        expiresAt?.let {
            val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it * 1000))
            val resource = if (it <= System.currentTimeMillis() / 1000) {
                R.string.subscription_expired_on
            } else {
                R.string.subscription_expire
            }
            add(context.getString(resource, date))
        }
    }.joinToString("\n")

    companion object {
        fun from(subscription: SubscriptionBean): SubscriptionSummary {
            val fields = subscription.subscriptionUserinfo.orEmpty().split(';').mapNotNull { item ->
                val parts = item.split('=', limit = 2)
                val value = parts.getOrNull(1)?.trim()?.toLongOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
                parts[0].trim().lowercase() to value
            }.toMap()
            val expiresAt = fields["expire"]?.takeIf { it in 1..Long.MAX_VALUE / 1000 }
            val total = fields["total"]?.takeIf { it > 0 }
            val upload = fields["upload"]
            val download = fields["download"]
            if (total != null || upload != null || download != null) {
                val up = upload ?: 0L
                val used = up + (download ?: 0L).coerceAtMost(Long.MAX_VALUE - up)
                return SubscriptionSummary(used, total?.let { (it - used).coerceAtLeast(0) }, expiresAt)
            }

            val used = subscription.bytesUsed ?: 0L
            val remaining = subscription.bytesRemaining ?: 0L
            return SubscriptionSummary(
                used.takeIf { it > 0 || remaining > 0 }?.coerceAtLeast(0),
                remaining.takeIf { it > 0 },
                expiresAt,
            )
        }
    }
}
