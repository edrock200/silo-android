package org.siloserver.silo.common.iptv.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.store.IptvStore

/**
 * Periodic background refresh (6 h, connected network): checks every stored,
 * enabled source of every profile through the in-process
 * [IptvRefreshScheduler] (so a refresh already running is shared and the
 * crash-loop guard applies). The app's worker factories build it with
 * `IptvRefreshWorker(context, params, koin.get(), koin.get())`.
 */
class IptvRefreshWorker(
    appContext: Context,
    params: WorkerParameters,
    private val store: IptvStore,
    private val scheduler: IptvRefreshScheduler,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val sources = withContext(Dispatchers.IO) { store.allSources() }.filter { it.enabled }
            IptvLog.i("background refresh check sources=${sources.size}")
            scheduler.checkAll(sources)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            IptvLog.w("background refresh failed (${e.javaClass.simpleName})")
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_NAME = "iptv-refresh"

        /** Schedule the periodic refresh (keeps an existing schedule). */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<IptvRefreshWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** Stop the periodic refresh (no source left on the device). */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }
    }
}
