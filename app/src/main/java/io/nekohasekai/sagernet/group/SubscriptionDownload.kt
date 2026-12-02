package io.nekohasekai.sagernet.group

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import io.nekohasekai.sagernet.Action
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.USER_AGENT
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.onIoDispatcher
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import libcore.HTTPClient
import moe.matsuri.nb4a.utils.Util
import java.io.File

internal class SubscriptionDownload(
    val body: ByteArray,
    val userInfo: String,
    val disposition: String,
) {
    fun openBody(headers: Bundle): ParcelFileDescriptor {
        // The body can exceed Binder's transaction limit. Share it as a read-only descriptor.
        val file = File.createTempFile("subscription-", ".tmp", app.cacheDir)
        try {
            file.writeBytes(body)
            headers.putString(USER_INFO, userInfo)
            headers.putString(DISPOSITION, disposition)
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally {
            file.delete()
        }
    }

    companion object {
        private const val USER_INFO = "Subscription-Userinfo"
        private const val DISPOSITION = "Content-Disposition"
        private const val MAX_BODY_BYTES = 16 * 1024 * 1024

        fun fetch(client: HTTPClient, link: String, userAgent: String): SubscriptionDownload {
            try {
                if (DataStore.appTLSVersion == "1.3") client.restrictedTLS()
                val response = client.newRequest().apply {
                    if (DataStore.allowInsecureOnRequest) allowInsecure()
                    setURL(link)
                    setUserAgent(userAgent.ifBlank { USER_AGENT })
                    setHeader("X-HWID", DataStore.effectiveSubscriptionHwid())
                    setHeader("X-Device-OS", "Android")
                    setHeader("X-Ver-OS", Build.VERSION.RELEASE)
                    setHeader("X-Device-Model", DataStore.effectiveSubscriptionDeviceName())
                }.execute()
                return SubscriptionDownload(
                    response.getContentLimited(MAX_BODY_BYTES),
                    Util.getStringBox(response.getHeader(USER_INFO)).take(16_384),
                    Util.getStringBox(response.getHeader(DISPOSITION)).take(16_384),
                )
            } finally {
                client.close()
            }
        }

        suspend fun fetchViaProxy(link: String, userAgent: String): SubscriptionDownload =
            onMainDispatcher {
                val service = CompletableDeferred<ISagerNetService?>()
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                        service.complete(ISagerNetService.Stub.asInterface(binder))
                    }

                    override fun onServiceDisconnected(name: ComponentName) {
                        service.complete(null)
                    }

                    override fun onNullBinding(name: ComponentName) {
                        service.complete(null)
                    }

                    override fun onBindingDied(name: ComponentName) {
                        service.complete(null)
                    }
                }
                val intent = Intent(app, SagerConnection.serviceClass).setAction(Action.SERVICE)
                try {
                    if (!app.bindService(intent, connection, 0)) {
                        error(app.getString(R.string.subscription_proxy_unavailable))
                    }
                    val endpoint = withTimeoutOrNull(3000) { service.await() }
                        ?: error(app.getString(R.string.subscription_proxy_unavailable))
                    onIoDispatcher {
                        val headers = Bundle()
                        val fd = endpoint.downloadSubscription(link, userAgent, headers)
                            ?: error(app.getString(R.string.subscription_proxy_unavailable))
                        SubscriptionDownload(
                            ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() },
                            headers.getString(USER_INFO).orEmpty(),
                            headers.getString(DISPOSITION).orEmpty(),
                        )
                    }
                } finally {
                    // Android may allocate a connection even when bindService returns false.
                    try {
                        app.unbindService(connection)
                    } catch (_: IllegalArgumentException) {
                    }
                }
            }
    }
}
