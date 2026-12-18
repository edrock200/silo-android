package org.siloserver.silo.common.iptv.sync

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.siloserver.silo.common.iptv.IptvChannel
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvSource
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.xtream.XtreamAccount
import org.siloserver.silo.common.iptv.xtream.XtreamAuthException
import org.siloserver.silo.common.iptv.xtream.XtreamEpgEntry

/**
 * The Xtream provider's own per-channel guide, read on demand (port of
 * `iptv_client_guide.dart`).
 *
 * Some panels fail `xmltv.php` or leave channels out. A channel that is shown
 * (grid rows on screen, channel list, mini guide, banner) with nothing stored
 * for the next hour has its listing read from `get_simple_data_table` (else
 * `get_short_epg&limit=12`) and stored under its [IptvChannel.guideKey]: at most
 * [MAX_CONCURRENT] at once, one in flight per channel, fresh for 2 h (a
 * failure is also marked so a failing provider is not hammered).
 * [onFilled] runs (debounced 400 ms) after rows arrived.
 */
class IptvGuideFallback(
    private val store: IptvStore,
    private val http: IptvHttp,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val onFilled: () -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val permits = Semaphore(MAX_CONCURRENT)
    private val inFlight = ConcurrentHashMap<String, Deferred<Boolean>>()
    private val offsets = ConcurrentHashMap<String, Long>()
    @Volatile private var notifyJob: Job? = null
    @Volatile private var filled = 0

    /** Read [channel]'s guide from the provider when needed and not fresh. True when rows were stored. */
    fun ensure(source: IptvSource, channel: IptvChannel): Deferred<Boolean> {
        val streamId = channel.xtreamId
        val key = channel.guideKey
        if (!source.config.isXtream || streamId == null || key == null) return CompletableDeferred(false)
        val flightKey = "${source.id}\u0000${channel.id}"
        inFlight[flightKey]?.let { return it }
        val result = CompletableDeferred<Boolean>()
        val existing = inFlight.putIfAbsent(flightKey, result)
        if (existing != null) return existing
        scope.launch(Dispatchers.IO) {
            try {
                result.complete(fill(source, channel, streamId, key))
            } catch (e: Throwable) {
                result.complete(false)
                if (e is CancellationException) throw e
            } finally {
                // A plain remove (not awaited from completion: that deadlocked in Plezilo).
                inFlight.remove(flightKey, result)
            }
        }
        return result
    }

    /** Forget a removed source's offsets. */
    fun forget(sourceId: String) {
        offsets.remove(sourceId)
    }

    private suspend fun fill(source: IptvSource, ch: IptvChannel, streamId: String, key: String): Boolean {
        val sourceId = source.id
        val now = nowMs() / 1000
        val fetched = store.guideFetchedAt(sourceId, ch.id)
        if (fetched != null && now - fetched < FRESH_FOR_SEC) return false
        if (store.hasProgrammes(sourceId, key, now, now + 3600)) return false
        return permits.withPermit {
            withContext(Dispatchers.IO) {
                try {
                    val api = http.xtream(source.config)
                    val offset = offsets.getOrPut(sourceId) { serverOffsetSec(sourceId) }
                    var entries: List<XtreamEpgEntry> = emptyList()
                    try {
                        entries = api.simpleDataTable(streamId, offset)
                    } catch (e: XtreamAuthException) {
                        throw e
                    } catch (e: Exception) {
                        IptvLog.d("channel guide table unavailable (${e.javaClass.simpleName}); trying the short guide")
                    }
                    if (entries.isEmpty()) entries = api.shortEpg(streamId, limit = 12, serverOffsetSec = offset)
                    val rows = entries.filter { it.stop > it.start && it.title.isNotEmpty() }.map {
                        IptvProgramme(epgChannelId = key, startSec = it.start, stopSec = it.stop, title = it.title, description = it.description)
                    }
                    store.putChannelProgrammes(sourceId, ch.id, key, rows, now)
                    if (rows.isEmpty()) return@withContext false
                    filled++
                    scheduleNotify()
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Marked anyway: a failing provider is not asked again for 2 h.
                    IptvLog.d("channel guide unavailable (${e.javaClass.simpleName})")
                    runCatching { store.putChannelProgrammes(sourceId, ch.id, key, emptyList(), now) }
                    false
                }
            }
        }
    }

    private fun serverOffsetSec(sourceId: String): Long {
        val raw = store.meta(sourceId, IptvMetaKeys.ACCOUNT) ?: return 0
        val account = runCatching { json.decodeFromString(XtreamAccount.serializer(), raw) }.getOrNull()
        return (account?.serverOffsetMinutes ?: 0) * 60L
    }

    @Synchronized
    private fun scheduleNotify() {
        if (notifyJob?.isActive == true) return
        notifyJob = scope.launch {
            delay(400)
            IptvLog.i("provider guide filled $filled channel(s)")
            filled = 0
            onFilled()
        }
    }

    companion object {
        const val MAX_CONCURRENT = 4
        const val FRESH_FOR_SEC = 2 * 3600L
    }
}
