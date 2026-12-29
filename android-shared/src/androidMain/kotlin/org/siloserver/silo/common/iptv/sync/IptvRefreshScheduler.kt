package org.siloserver.silo.common.iptv.sync

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.siloserver.silo.common.iptv.IptvGuideState
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvRefreshKind
import org.siloserver.silo.common.iptv.IptvRefreshStatus
import org.siloserver.silo.common.iptv.IptvSource
import org.siloserver.silo.common.iptv.IptvSyncPhase
import org.siloserver.silo.common.iptv.IptvSyncRecord
import org.siloserver.silo.common.iptv.store.IptvStore

/** A refresh of [sourceId] finished ([error] null on success). */
data class IptvRefreshEvent(val sourceId: String, val running: Boolean, val error: String? = null)

/**
 * Keeps IPTV sources fresh in the app process (port of `iptv_sync_service.dart`).
 *
 * - Watched sources are checked every 15 min; a source is refreshed when its
 *   playlist or guide is older than its interval or never read (a failure is
 *   retried after 30 min).
 * - **Automatic refreshes start late**: [startDelayMs] after [start] AND after
 *   [homeLoaded], at most [startDeadlineMs] after [start]. Asked refreshes
 *   ([refresh]) run at once.
 * - One source at a time; a running refresh of the same source is shared when
 *   it reads the same settings and parts, else the asked one follows it.
 * - **Crash-loop guard**: meta `refresh_running_since` is written before a
 *   refresh and cleared after. Found left behind (the app died mid-refresh),
 *   the first check counts `refresh_interrupted`, records the error
 *   `interrupted` and skips that source's automatic refresh for this run; from
 *   the second in a row `refresh_hold_until` = now + playlist interval. A
 *   refresh that finishes clears all three. Asked refreshes are never blocked.
 */
class IptvRefreshScheduler(
    private val store: IptvStore,
    private val http: IptvHttp,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val startDelayMs: Long = 60_000,
    private val startDeadlineMs: Long = 3 * 60_000,
    private val checkIntervalMs: Long = 15 * 60_000,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val watched = ConcurrentHashMap<String, IptvSource>()
    private val statuses = ConcurrentHashMap<String, MutableStateFlow<IptvRefreshStatus>>()
    /** What a refresh reads. */
    private data class Work(val source: IptvSource, val playlist: Boolean, val guide: Boolean, val vod: Boolean) {
        /** Nothing of [other] is left to do once this is done. */
        fun covers(other: Work) = source.config == other.source.config && (playlist || !other.playlist) &&
            (guide || !other.guide) && (vod || !other.vod)

        fun plus(other: Work) = Work(other.source, playlist || other.playlist, guide || other.guide, vod || other.vod)
    }
    private class Run(val work: Work, val result: CompletableDeferred<String?>) {
        @Volatile var job: Job? = null
    }
    private val running = ConcurrentHashMap<String, Run>()

    /** Asked for during a refresh that does not cover it (changed settings, other parts): runs right after. */
    private val waiting = HashMap<String, Run>()

    /** Sources removed during their refresh, whose rows it may still write. */
    private val removed = HashSet<String>()
    private val runsLock = Any()
    private val runLock = Mutex()
    private val markerLock = Mutex()
    private val markerChecked = HashSet<String>()
    private val skipThisRun = ConcurrentHashMap.newKeySet<String>()
    private val homeSignal = CompletableDeferred<Unit>()
    private var loop: Job? = null

    private val _events = MutableSharedFlow<IptvRefreshEvent>(extraBufferCapacity = 64)

    /** A refresh started or ended (the repository bumps its revision on the end). */
    val events: SharedFlow<IptvRefreshEvent> = _events.asSharedFlow()

    private val _automaticStarted = MutableStateFlow(false)
    val automaticStarted: StateFlow<Boolean> = _automaticStarted.asStateFlow()

    /** Begin the late start, then check watched sources every [checkIntervalMs]. Idempotent. */
    @Synchronized
    fun start() {
        if (loop != null) return
        loop = scope.launch {
            val began = nowMs()
            delay(startDelayMs)
            val left = startDeadlineMs - (nowMs() - began)
            if (left > 0) withTimeoutOrNull(left) { homeSignal.await() }
            _automaticStarted.value = true
            IptvLog.i("automatic refreshes start (${watched.size} source(s))")
            while (true) {
                runCatching { checkAll() }.onFailure { if (it is CancellationException) throw it }
                delay(checkIntervalMs)
            }
        }
    }

    /** Home finished its first load: automatic refreshes may start (after the start delay). */
    fun homeLoaded() {
        homeSignal.complete(Unit)
    }

    /** Replace the watched sources (the active scope's enabled ones). Checks new ones once started. */
    fun watch(sources: List<IptvSource>) {
        val ids = sources.map { it.id }.toSet()
        watched.keys.retainAll(ids)
        val added = sources.filter { watched.put(it.id, it) == null }
        sources.forEach { scope.launch(Dispatchers.IO) { loadStatus(it.id) } }
        if (_automaticStarted.value) added.forEach { s -> scope.launch { runCatching { check(s) } } }
    }

    fun status(sourceId: String): StateFlow<IptvRefreshStatus> = flow(sourceId).asStateFlow()

    private fun flow(sourceId: String) = statuses.getOrPut(sourceId) { MutableStateFlow(IptvRefreshStatus()) }

    fun isRunning(sourceId: String): Boolean = running.containsKey(sourceId)

    /** Forget a source that is being removed; a refresh under way is stopped and leaves nothing behind. */
    fun forget(sourceId: String) {
        synchronized(runsLock) {
            waiting.remove(sourceId)?.result?.complete("cancelled")
            running[sourceId]?.let { run ->
                removed += sourceId
                run.job?.cancel()
            }
        }
        watched.remove(sourceId)
        statuses.remove(sourceId)
        skipThisRun.remove(sourceId)
    }

    suspend fun loadStatus(sourceId: String) {
        try {
            withContext(Dispatchers.IO) {
                val playlist = store.syncRecord(sourceId, IptvSyncWorker.PLAYLIST_KIND)
                val guide = store.syncRecord(sourceId, IptvSyncWorker.EPG_KIND)
                val vod = store.syncRecord(sourceId, IptvSyncWorker.VOD_KIND)
                val state = store.meta(sourceId, IptvMetaKeys.GUIDE_STATE)?.let {
                    runCatching { json.decodeFromString(IptvGuideState.serializer(), it) }.getOrNull()
                }
                flow(sourceId).update { it.copy(playlist = playlist, guide = guide, vod = vod, guideState = state) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            IptvLog.d("sync state unreadable (${e.javaClass.simpleName})")
        }
    }

    /** Check every watched source, one after another. */
    suspend fun checkAll() {
        for (source in watched.values.toList()) check(source)
    }

    /** Check [sources] (background worker: every stored enabled source). */
    suspend fun checkAll(sources: List<IptvSource>) {
        for (source in sources) check(source)
    }

    /** Refresh [source] if it is stale and not held by the crash-loop guard. */
    suspend fun check(source: IptvSource) {
        if (!source.enabled || running.containsKey(source.id)) return
        if (guarded(source)) return
        val (playlist, guide, vod) = withContext(Dispatchers.IO) {
            Triple(
                store.syncRecord(source.id, IptvSyncWorker.PLAYLIST_KIND),
                store.syncRecord(source.id, IptvSyncWorker.EPG_KIND),
                store.syncRecord(source.id, IptvSyncWorker.VOD_KIND),
            )
        }
        val c = source.config
        val needPlaylist = stale(playlist, c.playlistRefreshHours)
        val needGuide = needPlaylist || stale(guide, c.epgRefreshHours)
        val needVod = c.isXtream && (needPlaylist || stale(vod, c.playlistRefreshHours))
        if (!needPlaylist && !needGuide && !needVod) return
        refreshNow(source, needPlaylist, needGuide, needVod).await()
    }

    private fun stale(r: IptvSyncRecord, hours: Int): Boolean {
        val now = nowMs()
        val last = r.lastSuccessMs
        if (last == null) {
            // Don't hammer a failing source: retry a failure after 30 minutes.
            val attempt = r.lastAttemptMs
            return attempt == null || now - attempt > 30 * 60_000L
        }
        return now - last > hours.coerceIn(1, 24 * 14) * 3_600_000L
    }

    /**
     * Refresh now (asked: never held by the late start or the guard). Shares or
     * follows a running refresh of the same source. Returns the first error, or null.
     */
    suspend fun refresh(source: IptvSource, kind: IptvRefreshKind = IptvRefreshKind.ALL): String? =
        refreshNow(source, kind.playlist, kind.guide, kind.vod).await()

    /** Start (or join) a refresh without waiting for it. */
    fun refreshAsync(source: IptvSource, kind: IptvRefreshKind = IptvRefreshKind.ALL): Deferred<String?> =
        refreshNow(source, kind.playlist, kind.guide, kind.vod)

    private fun refreshNow(source: IptvSource, playlist: Boolean, guide: Boolean, vod: Boolean): Deferred<String?> {
        val work = Work(source, playlist, guide, vod)
        val run = synchronized(runsLock) {
            val current = running[source.id]
            if (current != null) {
                if (current.work.covers(work)) return current.result
                val next = waiting[source.id]
                return Run(next?.work?.plus(work) ?: work, next?.result ?: CompletableDeferred()).also { waiting[source.id] = it }.result
            }
            Run(work, CompletableDeferred()).also { running[source.id] = it }
        }
        launchRun(run)
        return run.result
    }

    private fun launchRun(run: Run) {
        val (source, playlist, guide, vod) = run.work
        flow(source.id).update {
            it.copy(running = true, phase = if (playlist) IptvSyncPhase.PLAYLIST else IptvSyncPhase.GUIDE, count = 0, message = null)
        }
        _events.tryEmit(IptvRefreshEvent(source.id, running = true))
        // Atomic: a removal right after the start must still reach the clean-up below.
        val job = scope.launch(start = CoroutineStart.ATOMIC) {
            var error: String? = null
            try {
                error = runLock.withLock { run(source, playlist, guide, vod) }
            } catch (e: CancellationException) {
                error = "cancelled"
                throw e
            } catch (e: Exception) {
                error = "refresh failed (${e.javaClass.simpleName})"
            } finally {
                val next = synchronized(runsLock) {
                    if (removed.remove(source.id)) {
                        runCatching { store.deleteSource(source.id) }
                        statuses.remove(source.id)
                    }
                    running.remove(source.id, run)
                    waiting.remove(source.id)?.also { running[source.id] = it }
                }
                run.result.complete(error)
                _events.tryEmit(IptvRefreshEvent(source.id, running = false, error = error))
                next?.let(::launchRun)
            }
        }
        run.job = job
        synchronized(runsLock) { if (source.id in removed) job.cancel() }
    }

    private suspend fun run(source: IptvSource, playlist: Boolean, guide: Boolean, vod: Boolean): String? = withContext(Dispatchers.IO) {
        val id = source.id
        val status = flow(id)
        IptvLog.i("refresh started playlist=$playlist guide=$guide vod=$vod")
        checkMarkerOnce(source)
        runCatching { store.putMeta(id, RUNNING_SINCE_KEY, "${nowMs()}") }
        val worker = IptvSyncWorker(store, http, onProgress = { phase, count, message ->
            status.update { it.copy(phase = phase, count = count, message = message) }
        }, nowMs = nowMs)
        val error = try {
            runIptvRefreshSteps(worker, source, playlist, guide, vod)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "refresh failed (${e.javaClass.simpleName})"
        }
        runCatching {
            store.putMeta(id, RUNNING_SINCE_KEY, null)
            if (error == null) {
                store.putMeta(id, INTERRUPTED_KEY, null)
                store.putMeta(id, HOLD_UNTIL_KEY, null)
                skipThisRun.remove(id)
            }
        }
        loadStatus(id)
        status.update {
            it.copy(running = false, phase = if (error == null) IptvSyncPhase.DONE else IptvSyncPhase.FAILED, message = error)
        }
        IptvLog.i("refresh ${if (error == null) "finished" else "failed: $error"}")
        error
    }

    // ---- crash-loop guard ---------------------------------------------------------

    private suspend fun checkMarkerOnce(source: IptvSource) {
        markerLock.withLock {
            if (!markerChecked.add(source.id)) return
            withContext(Dispatchers.IO) { checkMarker(source) }
        }
    }

    private suspend fun checkMarker(source: IptvSource) {
        val id = source.id
        store.meta(id, RUNNING_SINCE_KEY) ?: return
        val count = (store.meta(id, INTERRUPTED_KEY)?.toIntOrNull() ?: 0) + 1
        store.putMeta(id, INTERRUPTED_KEY, "$count")
        store.putMeta(id, RUNNING_SINCE_KEY, null)
        store.recordSync(id, IptvSyncWorker.PLAYLIST_KIND, ok = false, error = INTERRUPTED_ERROR, nowMs = nowMs())
        skipThisRun += id
        if (count >= 2) {
            val until = nowMs() + source.config.playlistRefreshHours.coerceIn(1, 24 * 14) * 3_600_000L
            store.putMeta(id, HOLD_UNTIL_KEY, "$until")
            IptvLog.w("last refresh did not finish ($count in a row); automatic refresh waits for the next interval")
        } else {
            IptvLog.w("last refresh did not finish; automatic refresh skipped this run")
        }
        loadStatus(id)
    }

    /** True when the automatic refresh of [source] must wait (crash-loop guard). */
    private suspend fun guarded(source: IptvSource): Boolean {
        checkMarkerOnce(source)
        if (source.id in skipThisRun) return true
        val hold = withContext(Dispatchers.IO) { store.meta(source.id, HOLD_UNTIL_KEY)?.toLongOrNull() }
        return hold != null && nowMs() < hold
    }

    companion object {
        const val RUNNING_SINCE_KEY = "refresh_running_since"
        const val INTERRUPTED_KEY = "refresh_interrupted"
        const val HOLD_UNTIL_KEY = "refresh_hold_until"

        /** The sync error a source shows after a refresh the app died in. */
        const val INTERRUPTED_ERROR = "interrupted"
    }
}
