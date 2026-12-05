package io.nekohasekai.sagernet.bg

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteWorkManager
import io.nekohasekai.sagernet.database.RouteProfileDocument
import io.nekohasekai.sagernet.database.RouteProfiles
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.onIoDispatcher
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

internal class RouteProfileUpdater(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        var failed = false
        for (profile in RouteProfiles.all()) {
            val url = profile.sourceUrl ?: continue
            if (!profile.autoUpdate) continue
            try {
                val document = onIoDispatcher { RouteProfileDocument.download(url) }
                RouteProfiles.importProfile(document.profile, document.rules, replaceId = profile.id, automatic = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
        return if (failed) Result.retry() else Result.success()
    }

    companion object {
        private const val WORK_NAME = "RouteProfileUpdater"

        fun schedule() {
            RemoteWorkManager.getInstance(app).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<RouteProfileUpdater>(1, TimeUnit.DAYS)
                    .setInitialDelay(1, TimeUnit.DAYS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
        }
    }
}
