package org.siloserver.silo.common.iptv

import android.content.Context
import android.net.Uri
import java.io.File
import java.security.SecureRandom
import java.security.spec.KeySpec
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.siloserver.silo.common.iptv.live.IptvCatchup
import org.siloserver.silo.common.iptv.live.IptvCatchupMode
import org.siloserver.silo.common.iptv.live.numberChannels
import org.siloserver.silo.common.iptv.store.IptvChannelOverride
import org.siloserver.silo.common.iptv.store.IptvEpgChannels
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.sync.IptvGuideFallback
import org.siloserver.silo.common.iptv.sync.IptvHttp
import org.siloserver.silo.common.iptv.sync.IptvMetaKeys
import org.siloserver.silo.common.iptv.sync.IptvRefreshScheduler
import org.siloserver.silo.common.iptv.sync.IptvRefreshWorker
import org.siloserver.silo.common.iptv.xtream.XtreamAccount
import org.siloserver.silo.common.iptv.xtream.XtreamApi
import org.siloserver.silo.common.iptv.xtream.XtreamAuthException
import org.siloserver.silo.common.iptv.xtream.XtreamCredentials
import org.siloserver.silo.common.iptv.xtream.XtreamRequestException
import org.siloserver.silo.common.iptv.xtream.xtreamDouble
import org.siloserver.silo.common.iptv.xtream.xtreamLong
import org.siloserver.silo.common.iptv.xtream.xtreamString

/**
 * The single entry point of IPTV for screens, the player and the recorder
 * (port of Plezilo's `IptvClient` + `IptvSyncService` wiring). Everything is
 * per active Silo profile ([IptvScopeSource]); nothing goes to the Silo
 * server. Suspend functions run their database work on [io].
 *
 * Call [start] once (the Koin bootstrap does).
 */
class IptvRepository(
    private val context: Context,
    private val store: IptvStore,
    private val scopeSource: IptvScopeSource,
    private val scheduler: IptvRefreshScheduler,
    private val http: IptvHttp,
    private val appScope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Copies of picked playlist files. */
    val playlistDir: File = File(context.filesDir, "iptv_playlists"),
    /** Where the recorder writes (`<id>.ts`). */
    val recordingsDir: File = File(context.filesDir, "iptv_recordings"),
    /** Schedules (true) or cancels (false) the periodic background refresh ([IptvRefreshWorker.setScheduled]). */
    private val backgroundRefresh: (Context, Boolean) -> Unit = IptvRefreshWorker::setScheduled,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private val _sources = MutableStateFlow<List<IptvSource>>(emptyList())

    /** The active profile's sources, in the user's order (enabled or not). */
    val sources: StateFlow<List<IptvSource>> = _sources.asStateFlow()

    private val _hasLiveTv = MutableStateFlow(false)

    /** True when the profile has an enabled source with channels (or one being read for the first time): shows the Live TV tab. */
    val hasLiveTv: StateFlow<Boolean> = _hasLiveTv.asStateFlow()

    private val _liveTvResolved = MutableStateFlow(false)

    /** False until the active profile's sources were looked at: [hasLiveTv] says nothing yet. */
    val liveTvResolved: StateFlow<Boolean> = _liveTvResolved.asStateFlow()

    private val _dataRevision = MutableStateFlow(0L)

    /** Bumped after every refresh, scope change or user change: screens reload on it. */
    val dataRevision: StateFlow<Long> = _dataRevision.asStateFlow()

    private val _guideRevision = MutableStateFlow(0L)

    /** Bumped when programmes arrived outside a refresh (the provider's per-channel guide): guides re-read their schedule. */
    val guideRevision: StateFlow<Long> = _guideRevision.asStateFlow()

    private val _parentalUnlocked = MutableStateFlow(false)

    /** Locked groups are shown while true; false again on restart and on every profile switch. */
    val parentalUnlocked: StateFlow<Boolean> = _parentalUnlocked.asStateFlow()

    private val _scope = MutableStateFlow<IptvScope?>(null)

    /** The scope [sources] belong to. */
    val scope: StateFlow<IptvScope?> = _scope.asStateFlow()

    private val fallback = IptvGuideFallback(store, http, appScope, nowMs) { _guideRevision.value++ }
    private val shownLock = Mutex()
    @Volatile private var shownCache: ShownCache? = null
    private val detailCache = ConcurrentHashMap<String, Pair<Long, JsonObject>>()
    private val detailInFlight = ConcurrentHashMap<String, Deferred<JsonObject?>>()
    private val sourcesLock = Mutex()
    private var started = false

    private class ShownCache(
        val key: String,
        val channels: List<IptvShownChannel>,
        val byRef: Map<IptvChannelRef, IptvShownChannel>,
    )

    /** Follow the active scope and refresh events; start the refresh scheduler. Idempotent. */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        appScope.launch { scopeSource.scope.collect { guarded("scope change") { onScope(it) } } }
        appScope.launch {
            scheduler.events.collect { event ->
                if (!event.running) {
                    dropShown()
                    detailCache.clear()
                    bump()
                }
                recomputeHasLiveTv()
            }
        }
        scheduler.start()
        appScope.launch { guarded("sealing stored addresses") { withContext(io) { store.sealPlainRows() } } }
    }

    /** Home finished its first load: automatic refreshes may start. */
    fun homeLoaded() = scheduler.homeLoaded()

    /**
     * Runs [block]; a database or Keystore failure is logged and swallowed so
     * IPTV degrades to "no Live TV" instead of crashing the app.
     */
    private suspend inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            IptvLog.w("$what failed (${IptvRedactor.describe(e)})")
        }
    }

    private suspend fun onScope(scope: IptvScope?) {
        _liveTvResolved.value = false
        _parentalUnlocked.value = false
        _scope.value = scope
        dropShown()
        detailCache.clear()
        reloadSources()
        bump()
    }

    private fun bump() {
        _dataRevision.value++
    }

    /** Re-read the active scope's sources from the database. */
    suspend fun reloadSources() {
        sourcesLock.withLock {
            val scope = _scope.value
            val list = if (scope == null) {
                emptyList()
            } else {
                try {
                    withContext(io) { store.sources(scope.key) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // An unreadable iptv.db: the profile shows no Live TV rather than crashing the app.
                    IptvLog.w("sources not read (${IptvRedactor.describe(e)})")
                    emptyList()
                }
            }
            _sources.value = list
            scheduler.watch(list.filter { it.enabled })
        }
        recomputeHasLiveTv()
        if (_scope.value != null) _liveTvResolved.value = true
    }

    private suspend fun recomputeHasLiveTv() = guarded("live tv check") {
        while (true) {
            val sources = _sources.value
            val has = withContext(io) { sources.any { it.enabled && (store.channelCount(it.id) > 0 || scheduler.isRunning(it.id)) } }
            // A profile switch meanwhile: this answers for the profile before.
            if (_sources.value !== sources) continue
            _hasLiveTv.value = has
            break
        }
    }

    private fun enabledSources(): List<IptvSource> = _sources.value.filter { it.enabled }

    private fun sourceOf(id: String): IptvSource? = _sources.value.firstOrNull { it.id == id }

    // =========================================================================
    // Sources
    // =========================================================================

    /**
     * Add a source to the active profile. With [refresh], its channels are
     * read at once, then its guide and VOD (watch [status]).
     */
    suspend fun addSource(config: IptvSourceConfig, refresh: Boolean = true): IptvResult<IptvSource> {
        validate(config)?.let { return IptvResult.Failed(it) }
        val scope = _scope.value ?: return IptvResult.Failed(IptvError.Invalid("no active profile"))
        val source = IptvSource(
            id = IptvSource.newId(nowMs()),
            scopeKey = scope.key,
            sortIndex = (_sources.value.maxOfOrNull { it.sortIndex } ?: -1) + 1,
            enabled = true,
            createdAtMs = nowMs(),
            config = normalised(config),
        )
        IptvRedactor.registerAll(source.config)
        storeFailure("source not saved") { withContext(io) { store.putSource(source) } }?.let { return IptvResult.Failed(it) }
        IptvLog.i("source added type=${config.type}")
        backgroundRefresh(context, true)
        reloadSources()
        bump()
        if (refresh) {
            appScope.launch {
                scheduler.refresh(source, IptvRefreshKind.PLAYLIST)
                scheduler.refresh(source, IptvRefreshKind.GUIDE_AND_VOD)
            }
            // The tab shows while the first read runs.
            _hasLiveTv.value = true
        }
        return IptvResult.Ok(source)
    }

    /**
     * Runs a database/Keystore write; a failure (full disk, a broken
     * `iptv.db`, a Keystore that refuses to encrypt) becomes an error the
     * screen shows instead of a crash.
     */
    private suspend inline fun storeFailure(what: String, block: () -> Unit): IptvError? = try {
        block()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        IptvLog.w("$what (${IptvRedactor.describe(e)})")
        IptvError.Unknown(STORAGE_ERROR)
    }

    private fun normalised(config: IptvSourceConfig) = config.copy(
        name = config.name.trim(),
        m3uUrl = config.m3uUrl.trim(),
        xtreamServer = if (config.isXtream) XtreamCredentials.normaliseBaseUrl(config.xtreamServer) else config.xtreamServer.trim(),
        xtreamUsername = config.xtreamUsername.trim(),
        epgUrls = config.epgUrls.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        xtreamOutput = if (config.xtreamOutput == "m3u8") "m3u8" else "ts",
        userAgent = config.userAgent?.trim()?.ifEmpty { null },
        referrer = config.referrer?.trim()?.ifEmpty { null },
    )

    private fun validate(config: IptvSourceConfig): IptvError? = when {
        config.name.isBlank() -> IptvError.Invalid("name")
        config.type == IptvSourceType.M3U_URL && config.m3uUrl.isBlank() -> IptvError.Invalid("playlist address")
        config.type == IptvSourceType.M3U_FILE && config.m3uFilePath.isNullOrBlank() -> IptvError.Invalid("playlist file")
        config.isXtream && (config.xtreamServer.isBlank() || config.xtreamUsername.isBlank() || config.xtreamPassword.isEmpty()) ->
            IptvError.Invalid("xtream login")
        else -> null
    }

    /**
     * Change a source's settings. A changed playlist, login or guide list
     * reads the source again ([IptvRefreshKind.ALL]).
     */
    suspend fun updateSource(sourceId: String, config: IptvSourceConfig): IptvResult<IptvSource> {
        validate(config)?.let { return IptvResult.Failed(it) }
        val old = sourceOf(sourceId) ?: return IptvResult.Failed(IptvError.Invalid("unknown source"))
        val next = old.copy(config = normalised(config))
        IptvRedactor.registerAll(next.config)
        storeFailure("source not saved") { withContext(io) { store.putSource(next) } }?.let { return IptvResult.Failed(it) }
        val a = old.config
        val b = next.config
        val reread = a.type != b.type || a.m3uUrl != b.m3uUrl || a.m3uFilePath != b.m3uFilePath ||
            a.xtreamServer != b.xtreamServer || a.xtreamUsername != b.xtreamUsername || a.xtreamPassword != b.xtreamPassword ||
            a.epgUrls != b.epgUrls || a.useSourceEpg != b.useSourceEpg || a.includeVod != b.includeVod ||
            a.m3uMoviesAsVod != b.m3uMoviesAsVod || a.epgPastDays != b.epgPastDays || a.epgFutureDays != b.epgFutureDays
        dropShown()
        detailCache.clear()
        reloadSources()
        bump()
        if (reread && next.enabled) scheduler.refreshAsync(next, IptvRefreshKind.ALL)
        return IptvResult.Ok(next)
    }

    /** Called before a source is removed (the recorder stops its running recordings). */
    @Volatile var beforeRemoveSource: (suspend (sourceId: String) -> Unit)? = null

    /** Remove a source with every row and recording file it has. */
    suspend fun removeSource(sourceId: String) {
        val source = sourceOf(sourceId) ?: withContext(io) { store.source(sourceId) } ?: return
        beforeRemoveSource?.let { hook -> runCatching { hook(sourceId) } }
        // Before the rows go, so that a refresh under way cannot bring some back.
        scheduler.forget(sourceId)
        withContext(io) {
            for (path in store.recordingPaths(sourceId)) runCatching { File(path).delete() }
            store.deleteSource(sourceId)
            if (source.config.type == IptvSourceType.M3U_FILE) {
                source.config.m3uFilePath?.let { path ->
                    val file = File(path)
                    if (file.parentFile?.canonicalPath == playlistDir.canonicalPath) file.delete()
                }
            }
        }
        fallback.forget(sourceId)
        dropShown()
        reloadSources()
        bump()
        // The last source of the device (any profile) gone: no more background refreshes.
        val left = runCatching { withContext(io) { store.sourceCount() } }.getOrDefault(1)
        if (left == 0) backgroundRefresh(context, false)
    }

    suspend fun setEnabled(sourceId: String, enabled: Boolean) {
        withContext(io) { store.setSourceEnabled(sourceId, enabled) }
        dropShown()
        reloadSources()
        bump()
    }

    /** Store the user's order of the profile's sources. */
    suspend fun reorderSources(sourceIds: List<String>) {
        withContext(io) { store.setSourceOrder(sourceIds) }
        dropShown()
        reloadSources()
        bump()
    }

    /**
     * Copy a picked playlist file (`content://`) into app storage. Returns the
     * copy's path, for [IptvSourceConfig.m3uFilePath].
     */
    suspend fun importPlaylistFile(uri: Uri): IptvResult<String> = withContext(io) {
        try {
            playlistDir.mkdirs()
            val target = File(playlistDir, "${UUID.randomUUID()}.m3u")
            val input = context.contentResolver.openInputStream(uri) ?: return@withContext IptvResult.Failed(IptvError.FileNotFound)
            input.use { src -> target.outputStream().use { src.copyTo(it, 64 * 1024) } }
            IptvResult.Ok(target.absolutePath)
        } catch (e: Exception) {
            IptvLog.w("playlist file not copied (${e.javaClass.simpleName})")
            IptvResult.Failed(IptvError.FileNotFound)
        }
    }

    /** Read [sourceId] now (asked: never held back). Fire and forget; watch [status]. */
    fun refresh(sourceId: String, kind: IptvRefreshKind = IptvRefreshKind.ALL) {
        val source = sourceOf(sourceId) ?: return
        scheduler.refreshAsync(source, kind)
        appScope.launch { recomputeHasLiveTv() }
    }

    /** Read [sourceId] now and wait; returns the first error, or null. */
    suspend fun refreshAndWait(sourceId: String, kind: IptvRefreshKind = IptvRefreshKind.ALL): IptvError? {
        val source = sourceOf(sourceId) ?: return IptvError.Invalid("unknown source")
        return IptvError.fromMessage(scheduler.refresh(source, kind))
    }

    fun status(sourceId: String): StateFlow<IptvRefreshStatus> = scheduler.status(sourceId)

    /** Check a login before adding it. Never logs the address or login. */
    suspend fun testXtreamLogin(server: String, username: String, password: String, userAgent: String? = null): IptvResult<XtreamAccount> =
        withContext(io) {
            IptvRedactor.register(server)
            IptvRedactor.register(username)
            IptvRedactor.register(password)
            val api = XtreamApi(XtreamCredentials(server, username.trim(), password), http.client, userAgent)
            try {
                IptvResult.Ok(api.account())
            } catch (e: XtreamAuthException) {
                IptvResult.Failed(IptvError.LoginRefused)
            } catch (e: XtreamRequestException) {
                IptvResult.Failed(IptvError.fromMessage(e.message) ?: IptvError.Unknown(e.message))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                IptvResult.Failed(IptvError.Unknown(e.javaClass.simpleName))
            }
        }

    /** The last stored Xtream account answer of [sourceId]. */
    suspend fun xtreamAccount(sourceId: String): XtreamAccount? = withContext(io) {
        store.meta(sourceId, IptvMetaKeys.ACCOUNT)?.let { runCatching { json.decodeFromString(XtreamAccount.serializer(), it) }.getOrNull() }
    }

    // =========================================================================
    // Live
    // =========================================================================

    private fun lockedNames(source: IptvSource): Set<String> =
        if (_parentalUnlocked.value) emptySet() else source.config.lockedGroups.toSet()

    /** Live groups shown (not hidden, not locked while locked), per source in source order. */
    suspend fun groups(sourceId: String? = null): List<IptvGroup> = withContext(io) {
        val list = if (sourceId == null) enabledSources() else listOfNotNull(sourceOf(sourceId))
        list.flatMap { source ->
            val locked = lockedNames(source)
            store.groups(source.id, IptvGroupKind.LIVE).filter { !it.hidden && it.name !in locked }
                .map { it.copy(locked = it.name in source.config.lockedGroups) }
        }
    }

    /**
     * The channels shown, numbered: hidden channels, hidden groups and (while
     * locked) the parental groups left out; sources in the user's order,
     * groups in their order, playlist order inside. Cached until one of
     * those changes.
     */
    suspend fun shownChannels(): List<IptvShownChannel> = shownCacheNow().channels

    /** Counts the changes that can alter the list; others (a favourite, a reminder) keep it. */
    private val listRevision = java.util.concurrent.atomic.AtomicLong()

    /** The shown list is out of date. A build under way keeps its old key, so its result is not used either. */
    private fun dropShown() {
        listRevision.incrementAndGet()
        shownCache = null
    }

    private fun shownKey() = "${_scope.value?.key}:${listRevision.get()}:${_parentalUnlocked.value}:${_sources.value.hashCode()}"

    private suspend fun shownCacheNow(): ShownCache {
        val key = shownKey()
        shownCache?.takeIf { it.key == key }?.let { return it }
        return shownLock.withLock {
            shownCache?.takeIf { it.key == key }?.let { return@withLock it }
            val built = withContext(io) { buildShown() }
            val cache = ShownCache(key, built, built.associateBy { it.ref })
            shownCache = cache
            cache
        }
    }

    private fun buildShown(): List<IptvShownChannel> {
        val sources = enabledSources()
        val all = ArrayList<IptvChannel>()
        for (source in sources) {
            val locked = lockedNames(source)
            val groups = store.groups(source.id, IptvGroupKind.LIVE, withCounts = false)
            val hiddenGroups = groups.filter { it.hidden || it.name in locked }.map { it.name }.toSet()
            val order = groups.withIndex().associate { it.value.name to it.index }
            val visible = store.channels(source.id).filter { !it.hidden && (it.group == null || it.group !in hiddenGroups) }
            all += visible.sortedWith(
                compareBy<IptvChannel> { ch -> ch.group?.let { order[it] ?: (1 shl 20) } ?: -1 }.thenBy { it.sortIndex },
            )
        }
        val numbering = sources.associate { it.id to it.config.numbering }
        return numberChannels(all) { numbering[it] ?: IptvChannelNumbering.PLAYLIST }
    }

    /** The shown list if already built (never builds it). */
    private fun warm(): ShownCache? {
        val key = shownKey()
        return shownCache?.takeIf { it.key == key }
    }

    /** One channel: as shown (with its number) or, when hidden/locked, as stored (its own number). */
    suspend fun channel(sourceId: String, channelId: String): IptvShownChannel? {
        warm()?.byRef?.get(IptvChannelRef(sourceId, channelId))?.let { return it }
        val ch = withContext(io) { store.channel(sourceId, channelId) } ?: return null
        return IptvShownChannel(ch, ch.number ?: ch.playlistNumber.orEmpty())
    }

    /** Shown channels for [refs], in that order (hidden ones left out); reads one by one when the list is cold. */
    suspend fun shownByRefs(refs: List<IptvChannelRef>): List<IptvShownChannel> {
        warm()?.let { cache -> return refs.mapNotNull { cache.byRef[it] } }
        return withContext(io) {
            refs.groupBy { it.sourceId }.flatMap { (sourceId, list) ->
                val source = sourceOf(sourceId)?.takeIf { it.enabled } ?: return@flatMap emptyList()
                val locked = lockedNames(source)
                val hidden = store.groups(sourceId, IptvGroupKind.LIVE, withCounts = false)
                    .filter { it.hidden || it.name in locked }.map { it.name }.toSet()
                store.channelsByIds(sourceId, list.map { it.channelId })
                    .filter { !it.hidden && (it.group == null || it.group !in hidden) }
                    .map { IptvShownChannel(it, it.number ?: it.playlistNumber.orEmpty()) }
            }.let { found -> val byRef = found.associateBy { it.ref }; refs.mapNotNull { byRef[it] } }
        }
    }

    private fun shiftSeconds(source: IptvSource?, ch: IptvChannel): Long =
        ((source?.config?.epgShiftMinutes ?: 0) + ch.shiftMinutes) * 60L + Math.round((ch.tvgShiftHours ?: 0.0) * 3600)

    private fun storedNowNext(ch: IptvChannel, nowSec: Long): IptvNowNext? {
        val key = ch.guideKey?.takeIf { it.isNotEmpty() } ?: return null
        val shift = shiftSeconds(sourceOf(ch.sourceId), ch)
        val rows = store.programmes(ch.sourceId, nowSec - Math.abs(shift), nowSec + 12 * 3600 + Math.abs(shift), setOf(key))
            .map { it.shifted(shift) }.sortedBy { it.startSec }
        var current: IptvProgramme? = null
        var next: IptvProgramme? = null
        for (p in rows) {
            if (p.startSec <= nowSec && p.stopSec > nowSec) {
                if (current == null) current = p
            } else if (p.startSec > nowSec && next == null) {
                next = p
            }
        }
        return if (current != null || next != null) IptvNowNext(current, next) else null
    }

    /**
     * Now and next on each channel: the stored guide, else (Xtream) the
     * provider's per-channel guide, waited for up to 8 s.
     */
    suspend fun nowNext(refs: List<IptvChannelRef>, atEpochMs: Long? = null): Map<IptvChannelRef, IptvNowNext> = coroutineScope {
        val nowSec = (atEpochMs ?: nowMs()) / 1000
        refs.distinct().map { ref ->
            async(io) {
                val ch = warm()?.byRef?.get(ref)?.channel ?: store.channel(ref.sourceId, ref.channelId)
                    ?: return@async ref to IptvNowNext.EMPTY
                storedNowNext(ch, nowSec)?.let { return@async ref to it }
                val source = sourceOf(ref.sourceId) ?: return@async ref to IptvNowNext.EMPTY
                val filled = withTimeoutOrNull(8_000) { fallback.ensure(source, ch).await() } ?: false
                ref to ((if (filled) storedNowNext(ch, nowSec) else null) ?: IptvNowNext.EMPTY)
            }
        }.awaitAll().toMap()
    }

    /**
     * Programmes overlapping `[fromSec, toSec)` of [refs] (null: every shown
     * channel), shifted, by channel. Two channels may share a guide channel.
     */
    suspend fun schedule(refs: List<IptvChannelRef>?, fromSec: Long, toSec: Long): Map<IptvChannelRef, List<IptvProgramme>> {
        val channels = if (refs == null) shownChannels() else refs.mapNotNull { channel(it.sourceId, it.channelId) }
        return withContext(io) {
            val out = LinkedHashMap<IptvChannelRef, MutableList<IptvProgramme>>()
            for ((sourceId, list) in channels.groupBy { it.channel.sourceId }) {
                val source = sourceOf(sourceId)
                val byKey = HashMap<String, MutableList<IptvShownChannel>>()
                var maxShift = 0L
                for (s in list) {
                    val key = s.channel.guideKey?.takeIf { it.isNotEmpty() } ?: continue
                    byKey.getOrPut(key) { ArrayList() } += s
                    maxShift = maxOf(maxShift, Math.abs(shiftSeconds(source, s.channel)))
                }
                if (byKey.isEmpty()) continue
                val rows = store.programmes(
                    sourceId,
                    fromSec - maxShift,
                    toSec + maxShift,
                    if (byKey.size > 2000) null else byKey.keys,
                )
                for (p in rows) {
                    val targets = byKey[p.epgChannelId] ?: continue
                    for (t in targets) {
                        val shifted = p.shifted(shiftSeconds(source, t.channel))
                        if (shifted.stopSec <= fromSec || shifted.startSec >= toSec) continue
                        out.getOrPut(t.ref) { ArrayList() } += shifted
                    }
                }
            }
            out.values.forEach { list -> list.sortBy { it.startSec } }
            out
        }
    }

    /**
     * Guide rows on screen: channels without a stored guide get the
     * provider's per-channel guide (Xtream) in the background; [guideRevision]
     * bumps when rows arrive.
     */
    fun guideRowsShown(refs: List<IptvChannelRef>) {
        if (refs.isEmpty()) return
        appScope.launch(io) {
            guarded("guide rows") {
                for ((sourceId, list) in refs.groupBy { it.sourceId }) {
                    val source = sourceOf(sourceId)?.takeIf { it.config.isXtream } ?: continue
                    val cache = warm()
                    val channels = if (cache != null) list.mapNotNull { cache.byRef[it]?.channel }
                    else store.channelsByIds(sourceId, list.map { it.channelId })
                    channels.forEach { fallback.ensure(source, it) }
                }
            }
        }
    }

    /** Shown channels whose name contains [query] (or whose number is it). */
    suspend fun searchChannels(query: String, limit: Int = 30): List<IptvShownChannel> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        warm()?.let { cache ->
            return cache.channels.filter { it.channel.name.lowercase().contains(q) || it.number == q }.take(limit)
        }
        val refs = withContext(io) {
            enabledSources().flatMap { s -> store.searchChannels(s.id, q, limit * 2).map { it.ref } }
        }
        return shownByRefs(refs).take(limit)
    }

    /** Programmes (running or later) whose title contains [query], with a channel showing each. */
    suspend fun searchProgrammes(query: String, limit: Int = 30): List<IptvProgrammeHit> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val nowSec = nowMs() / 1000
        val hits = ArrayList<IptvProgrammeHit>()
        for (source in enabledSources()) {
            val rows = withContext(io) { store.searchProgrammes(source.id, q, nowSec, limit * 2) }
            if (rows.isEmpty()) continue
            val keys = rows.map { it.epgChannelId }.toSet()
            val ids = withContext(io) { store.channelIdsByEpg(source.id, keys) }
            val byKey = HashMap<String, IptvShownChannel>()
            for (s in shownByRefs(ids.map { IptvChannelRef(source.id, it) })) {
                s.channel.guideKey?.let { byKey.putIfAbsent(it, s) }
            }
            for (p in rows) {
                val target = byKey[p.epgChannelId] ?: continue
                hits += IptvProgrammeHit(target, p.shifted(shiftSeconds(source, target.channel)))
                if (hits.size >= limit) return hits
            }
        }
        return hits
    }

    // ---- favourites and recents ----------------------------------------------

    /** Favourite channels in their saved order (per source, sources in order). */
    suspend fun favorites(): List<IptvShownChannel> {
        val refs = withContext(io) {
            enabledSources().flatMap { s -> store.favoriteChannelIds(s.id).map { IptvChannelRef(s.id, it) } }
        }
        return shownByRefs(refs)
    }

    suspend fun isFavorite(ref: IptvChannelRef): Boolean =
        withContext(io) { ref.channelId in store.favoriteChannelIds(ref.sourceId) }

    /** Add or remove a favourite; returns true when it is now a favourite. */
    suspend fun toggleFavorite(ref: IptvChannelRef): Boolean {
        val now = withContext(io) {
            val ids = store.favoriteChannelIds(ref.sourceId).toMutableList()
            val added = if (ref.channelId in ids) {
                ids.remove(ref.channelId)
                false
            } else {
                ids += ref.channelId
                true
            }
            store.setFavoriteChannelIds(ref.sourceId, ids)
            added
        }
        bump()
        return now
    }

    /** Store a new favourite order (refs of several sources are split per source). */
    suspend fun reorderFavorites(refs: List<IptvChannelRef>) {
        withContext(io) {
            for ((sourceId, list) in refs.groupBy { it.sourceId }) {
                val rest = store.favoriteChannelIds(sourceId).filter { id -> list.none { it.channelId == id } }
                store.setFavoriteChannelIds(sourceId, list.map { it.channelId } + rest)
            }
        }
        bump()
    }

    /** Recently watched channels, newest first (all sources of the profile). */
    suspend fun recents(limit: Int = 30): List<IptvShownChannel> {
        val refs = withContext(io) {
            enabledSources().flatMap { s -> store.recents(s.id).map { (id, at) -> Triple(s.id, id, at) } }
                .sortedByDescending { it.third }.take(limit).map { IptvChannelRef(it.first, it.second) }
        }
        return shownByRefs(refs)
    }

    suspend fun addRecent(ref: IptvChannelRef) = withContext(io) { store.addRecent(ref.sourceId, ref.channelId, nowMs()) }

    // ---- playback ----------------------------------------------------------------

    /** HTTP headers for [channel]'s streams: the source's, then the channel's own. */
    fun headersOf(source: IptvSource, channel: IptvChannel): Map<String, String> = source.config.streamHeaders() + channel.headers

    private fun liveUrlOf(source: IptvSource, ch: IptvChannel): String? {
        val c = source.config
        if (ch.xtreamId != null && c.isXtream) return http.xtream(c).liveUrl(ch.xtreamId, if (c.xtreamOutput == "m3u8") "m3u8" else "ts")
        return ch.url.ifEmpty { null }
    }

    private fun serverOffsetSec(sourceId: String): Long {
        val raw = store.meta(sourceId, IptvMetaKeys.ACCOUNT) ?: return 0
        return (runCatching { json.decodeFromString(XtreamAccount.serializer(), raw) }.getOrNull()?.serverOffsetMinutes ?: 0) * 60L
    }

    /** The channel's archive window now, or null without catch-up. */
    fun catchupWindow(channel: IptvChannel): IptvCatchupWindow? {
        if (!channel.hasCatchup) return null
        val days = (channel.catchupDays ?: 0).coerceIn(0, 30)
        if (days <= 0) return null
        val now = nowMs()
        return IptvCatchupWindow(now - days * 86_400_000L, now, days)
    }

    /**
     * The archive address of a channel from [startEpochMs] for [durationMs]
     * (default: up to now), or null. Never log it.
     */
    suspend fun catchupUrl(sourceId: String, channelId: String, startEpochMs: Long, durationMs: Long? = null): String? = withContext(io) {
        val source = sourceOf(sourceId) ?: store.source(sourceId) ?: return@withContext null
        val ch = store.channel(sourceId, channelId) ?: return@withContext null
        catchupUrlOf(source, ch, startEpochMs, durationMs)
    }

    private fun catchupUrlOf(source: IptvSource, ch: IptvChannel, startEpochMs: Long, durationMs: Long?): String? {
        if (!ch.hasCatchup) return null
        val nowSec = nowMs() / 1000
        val startSec = startEpochMs / 1000
        val lengthSec = (durationMs?.div(1000)) ?: (nowSec - startSec)
        if (lengthSec <= 0) return null
        val c = source.config
        if (ch.catchupMode == IptvCatchupMode.XTREAM && c.isXtream && ch.xtreamId != null) {
            return http.xtream(c).timeshiftUrl(ch.xtreamId, startSec, lengthSec, serverOffsetSec(source.id), c.xtreamTimeshiftPhp)
        }
        val live = liveUrlOf(source, ch) ?: return null
        return IptvCatchup.build(ch.catchupMode, live, ch.catchupSource, startSec, lengthSec, nowSec)
    }

    /**
     * What the player opens for a channel: live, or (with [atEpochMs] inside
     * the archive and more than 45 s behind now) the catch-up address from
     * that point. [recordRecent] adds it to recents.
     */
    suspend fun liveStream(
        sourceId: String,
        channelId: String,
        atEpochMs: Long? = null,
        recordRecent: Boolean = true,
    ): IptvResult<IptvStreamRequest> = withContext(io) {
        val source = sourceOf(sourceId) ?: store.source(sourceId)
            ?: return@withContext IptvResult.Failed(IptvError.Invalid("unknown source"))
        val ch = store.channel(sourceId, channelId) ?: return@withContext IptvResult.Failed(IptvError.Invalid("unknown channel"))
        val live = liveUrlOf(source, ch) ?: return@withContext IptvResult.Failed(IptvError.Invalid("no address"))
        if (recordRecent) runCatching { store.addRecent(sourceId, channelId, nowMs()) }
        val window = catchupWindow(ch)
        val headers = headersOf(source, ch)
        IptvLog.i(
            "tuning channel catchup=${if (window != null) "${window.days}d/${ch.catchupMode.id}" else "none"} " +
                "headers=${headers.keys.joinToString(",")}",
        )
        val now = nowMs()
        if (atEpochMs != null && now - atEpochMs > LIVE_EDGE_SLACK_MS) {
            if (window == null || atEpochMs < window.startEpochMs) {
                return@withContext IptvResult.Failed(IptvError.Invalid("outside the archive"))
            }
            val url = catchupUrlOf(source, ch, atEpochMs, null)
                ?: return@withContext IptvResult.Failed(IptvError.Invalid("no archive address"))
            IptvLog.i("catch-up from ${(now - atEpochMs) / 60_000} min ago")
            return@withContext IptvResult.Ok(IptvStreamRequest(url, headers, isLive = false, catchup = window, startedAtEpochMs = atEpochMs))
        }
        IptvResult.Ok(IptvStreamRequest(live, headers, isLive = true, catchup = window))
    }

    /** What the recorder fetches for a channel (its live address and headers). */
    suspend fun recordingTarget(sourceId: String, channelId: String): IptvStreamRequest? =
        (liveStream(sourceId, channelId, recordRecent = false) as? IptvResult.Ok)?.value

    /** A movie or episode ([itemId] `m…` / `e…`). */
    suspend fun vodStream(sourceId: String, itemId: String): IptvResult<IptvStreamRequest> = withContext(io) {
        val source = sourceOf(sourceId) ?: store.source(sourceId)
            ?: return@withContext IptvResult.Failed(IptvError.Invalid("unknown source"))
        val c = source.config
        when (val parsed = IptvItemId.parse(itemId)) {
            is IptvItemId.Movie -> {
                val row = store.vodRow(sourceId, IptvGroupKind.MOVIE, parsed.streamId)
                if (!c.isXtream) {
                    val url = row?.url ?: return@withContext IptvResult.Failed(IptvError.Invalid("unknown movie"))
                    return@withContext IptvResult.Ok(IptvStreamRequest(url, c.streamHeaders() + row.headers, isLive = false))
                }
                val ext = row?.extension ?: detailCache["$sourceId:vod:${parsed.streamId}"]?.second?.let { data ->
                    xtreamString((data["movie_data"] as? JsonObject)?.get("container_extension"))
                } ?: "mp4"
                IptvResult.Ok(IptvStreamRequest(http.xtream(c).movieUrl(parsed.streamId, ext), c.streamHeaders(), isLive = false))
            }
            is IptvItemId.Episode -> {
                if (!c.isXtream) return@withContext IptvResult.Failed(IptvError.Invalid("not xtream"))
                val data = when (val r = providerCall { seriesData(source, parsed.seriesId) }) {
                    is IptvResult.Failed -> return@withContext r
                    is IptvResult.Ok -> r.value
                }
                val row = episodesBySeason(data).values.flatten().firstOrNull { xtreamString(it["id"]) == parsed.episodeId }
                val ext = xtreamString(row?.get("container_extension")) ?: "mp4"
                IptvResult.Ok(IptvStreamRequest(http.xtream(c).seriesUrl(parsed.episodeId, ext), c.streamHeaders(), isLive = false))
            }
            else -> IptvResult.Failed(IptvError.Invalid("not a movie or episode"))
        }
    }

    /** A finished recording's file (null while its channel's group is locked). */
    suspend fun recordingStream(recordingId: String): IptvStreamRequest? = withContext(io) {
        val row = store.recording(recordingId) ?: return@withContext null
        if (isChannelLocked(row.sourceId, row.channelId)) return@withContext null
        val path = row.path ?: return@withContext null
        val file = File(path)
        if (!file.isFile) null else IptvStreamRequest(Uri.fromFile(file).toString(), emptyMap(), isLive = false)
    }

    // =========================================================================
    // Editors
    // =========================================================================

    /** Every group of a source (hidden and locked included), with counts and flags. */
    suspend fun allGroups(sourceId: String, kind: IptvGroupKind = IptvGroupKind.LIVE): List<IptvGroup> = withContext(io) {
        val locked = sourceOf(sourceId)?.config?.lockedGroups?.toSet().orEmpty()
        store.groups(sourceId, kind).map { it.copy(locked = kind == IptvGroupKind.LIVE && it.name in locked) }
    }

    suspend fun setGroupHidden(sourceId: String, kind: IptvGroupKind, groupId: String, hidden: Boolean) {
        withContext(io) { store.setGroupHidden(sourceId, kind, groupId, hidden) }
        dropShown()
        bump()
    }

    suspend fun setGroupOrder(sourceId: String, kind: IptvGroupKind, orderedGroupIds: List<String>) {
        withContext(io) { store.setGroupOrder(sourceId, kind, orderedGroupIds) }
        dropShown()
        bump()
    }

    /**
     * Lock or unlock a live group (by name) behind the IPTV PIN. False, with
     * nothing changed, when the group would be unlocked while a PIN is set
     * and [unlockParental] hasn't been passed: the screen asks for the PIN.
     */
    suspend fun setGroupLocked(sourceId: String, groupName: String, locked: Boolean): Boolean {
        val source = sourceOf(sourceId) ?: return false
        if (!locked && groupName in source.config.lockedGroups && !_parentalUnlocked.value && hasParentalPin()) return false
        val names = source.config.lockedGroups.toMutableList()
        if (locked && groupName !in names) names += groupName
        if (!locked) names.remove(groupName)
        return updateSource(sourceId, source.config.copy(lockedGroups = names)) is IptvResult.Ok
    }

    /**
     * Takes the lock off a group when [pin] is right. Other locked groups
     * stay hidden unless they were already shown.
     */
    suspend fun unlockGroupWithPin(sourceId: String, groupName: String, pin: String): Boolean {
        val wasUnlocked = _parentalUnlocked.value
        if (!unlockParental(pin)) return false
        return try {
            setGroupLocked(sourceId, groupName, false)
        } finally {
            // Also when the screen is left meanwhile.
            if (!wasUnlocked) lockParental()
        }
    }

    /** Every channel of a source in playlist order (hidden ones included): the channel editor. */
    suspend fun editorChannels(sourceId: String): List<IptvChannel> = withContext(io) { store.channels(sourceId) }

    suspend fun channelOverride(sourceId: String, channelId: String): IptvChannelOverride? =
        withContext(io) { store.channelOverride(sourceId, channelId) }

    /** Save the user's changes to a channel (hide, rename, number, guide id, shift). */
    suspend fun setChannelOverride(sourceId: String, channelId: String, override: IptvChannelOverride) {
        withContext(io) { store.setChannelOverride(sourceId, channelId, override) }
        dropShown()
        bump()
    }

    /** The source's guide channels (to pick a channel's guide by hand). */
    suspend fun guideChannels(sourceId: String): IptvEpgChannels = withContext(io) { store.epgChannels(sourceId) }

    // =========================================================================
    // Parental lock
    // =========================================================================

    suspend fun hasParentalPin(): Boolean {
        val scope = _scope.value ?: return false
        return try {
            withContext(io) { store.scopeSecret(scope.key, PIN_KEY) } != null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            IptvLog.w("PIN not read (${IptvRedactor.describe(e)})")
            false
        }
    }

    /**
     * Set (or with null, remove) the profile's IPTV PIN (stored as a salted
     * PBKDF2 hash, encrypted). A stored PIN is only replaced or removed with
     * [current], whatever the screen believed. False when that is wrong or
     * the PIN could not be stored (the screen says so; nothing changed).
     */
    suspend fun setParentalPin(pin: String?, current: String? = null): Boolean {
        val scope = _scope.value ?: return false
        if (hasParentalPin() && !(current != null && isParentalPin(current))) return false
        storeFailure("PIN not saved") {
            withContext(io) { store.putScopeSecret(scope.key, PIN_KEY, pin?.let { PinHash.hash(it).toByteArray() }) }
        }?.let { return false }
        if (pin == null) lockParental()
        return true
    }

    /**
     * Show locked groups when [pin] is right. False without a PIN, with a
     * wrong one, or when the stored PIN cannot be read (logged; locked groups stay hidden).
     */
    suspend fun unlockParental(pin: String): Boolean {
        val ok = isParentalPin(pin)
        if (ok && !_parentalUnlocked.value) {
            _parentalUnlocked.value = true
            dropShown()
            bump()
        }
        return ok
    }

    /** Whether [pin] is the stored PIN; shows nothing. */
    suspend fun isParentalPin(pin: String): Boolean {
        val scope = _scope.value ?: return false
        val stored = try {
            withContext(io) { store.scopeSecret(scope.key, PIN_KEY) }?.toString(Charsets.UTF_8)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            IptvLog.w("PIN not read (${IptvRedactor.describe(e)})")
            null
        } ?: return false
        return withContext(Dispatchers.Default) { PinHash.verify(pin, stored) }
    }

    fun lockParental() {
        if (!_parentalUnlocked.value) return
        _parentalUnlocked.value = false
        dropShown()
        bump()
    }

    // =========================================================================
    // VOD
    // =========================================================================

    private fun hiddenCategories(source: IptvSource, kind: IptvGroupKind): Set<String> {
        val locked = lockedNames(source)
        return store.groups(source.id, kind, withCounts = false).filter { it.hidden || it.name in locked }.map { it.id }.toSet()
    }

    /** Whether the source has movies / series stored. */
    suspend fun vodCounts(sourceId: String): Pair<Int, Int> = withContext(io) {
        store.vodCount(sourceId, IptvGroupKind.MOVIE) to store.vodCount(sourceId, IptvGroupKind.SERIES)
    }

    /** Movie or series categories shown (not hidden, not locked while locked), with counts. */
    suspend fun vodCategories(sourceId: String, kind: IptvGroupKind): List<IptvGroup> = withContext(io) {
        val source = sourceOf(sourceId) ?: return@withContext emptyList()
        val locked = lockedNames(source)
        store.groups(sourceId, kind).filter { !it.hidden && it.name !in locked }
    }

    /** One page of movies or series; hidden and locked categories left out. */
    suspend fun vodPage(
        sourceId: String,
        kind: IptvGroupKind,
        categoryId: String? = null,
        sort: IptvVodSort = IptvVodSort.PLAYLIST,
        descending: Boolean = false,
        search: String? = null,
        offset: Int = 0,
        limit: Int = 60,
    ): IptvVodPage = withContext(io) {
        val source = sourceOf(sourceId) ?: return@withContext IptvVodPage(emptyList(), 0, emptyMap())
        val (rows, total) = store.vodPage(
            sourceId, kind, offset, limit,
            categoryIds = categoryId?.let { setOf(it) },
            search = search,
            sort = sort,
            descending = descending,
            hiddenCategoryIds = hiddenCategories(source, kind),
        )
        IptvVodPage(rows, total, store.progressFor(sourceId, rows.map { it.itemId }))
    }

    private suspend fun cachedDetail(key: String, fetch: () -> JsonObject?): JsonObject? {
        detailCache[key]?.let { (at, data) -> if (nowMs() - at < DETAIL_FRESH_MS) return data }
        val flight = detailInFlight[key] ?: run {
            val created = appScope.async(io, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try {
                    fetch()?.also {
                        detailCache[key] = nowMs() to it
                        if (detailCache.size > 40) detailCache.keys.firstOrNull()?.let(detailCache::remove)
                    }
                } finally {
                    detailInFlight.remove(key)
                }
            }
            val existing = detailInFlight.putIfAbsent(key, created)
            if (existing != null) {
                created.cancel()
                existing
            } else {
                created.start()
                created
            }
        }
        return flight.await()
    }

    private suspend fun vodData(source: IptvSource, streamId: String): JsonObject? {
        if (!source.config.isXtream) return null
        val api = http.xtream(source.config)
        return cachedDetail("${source.id}:vod:$streamId") { api.vodInfo(streamId) }
    }

    private suspend fun seriesData(source: IptvSource, seriesId: String): JsonObject? {
        if (!source.config.isXtream) return null
        val api = http.xtream(source.config)
        return cachedDetail("${source.id}:series:$seriesId") { api.seriesInfo(seriesId) }
    }

    private inline fun <T> providerCall(block: () -> T): IptvResult<T> = try {
        IptvResult.Ok(block())
    } catch (e: XtreamAuthException) {
        IptvResult.Failed(IptvError.LoginRefused)
    } catch (e: XtreamRequestException) {
        IptvResult.Failed(IptvError.fromMessage(e.message) ?: IptvError.Unknown(e.message))
    }

    /** A movie's details (`get_vod_info`, cached 30 min) merged with its stored row. */
    suspend fun movie(sourceId: String, itemId: String): IptvResult<IptvMovieDetail> {
        val streamId = (IptvItemId.parse(itemId) as? IptvItemId.Movie)?.streamId
            ?: return IptvResult.Failed(IptvError.Invalid("not a movie"))
        val source = sourceOf(sourceId) ?: return IptvResult.Failed(IptvError.Invalid("unknown source"))
        val row = withContext(io) { store.vodRow(sourceId, IptvGroupKind.MOVIE, streamId) }
        val fetched = providerCall { vodData(source, streamId) }
        val data = (fetched as? IptvResult.Ok)?.value
        if (row == null && data == null) return (fetched as? IptvResult.Failed) ?: IptvResult.Failed(IptvError.Invalid("unknown movie"))
        val info = data?.get("info") as? JsonObject ?: JsonObject(emptyMap())
        val movieData = data?.get("movie_data") as? JsonObject ?: JsonObject(emptyMap())
        val progress = withContext(io) { store.progress(sourceId, itemId) }
        val durationSec = xtreamLong(info["duration_secs"]) ?: durationText(xtreamString(info["duration"]))
        val release = xtreamString(info["releasedate"]) ?: xtreamString(info["release_date"])
        return IptvResult.Ok(
            IptvMovieDetail(
                sourceId = sourceId,
                itemId = itemId,
                streamId = streamId,
                title = xtreamString(info["name"]) ?: xtreamString(movieData["name"]) ?: row?.name ?: streamId,
                originalTitle = xtreamString(info["o_name"]),
                plot = xtreamString(info["plot"]) ?: xtreamString(info["description"]) ?: row?.plot,
                year = yearOf(release) ?: row?.year,
                releaseDate = release,
                poster = xtreamString(info["movie_image"]) ?: xtreamString(info["cover_big"]) ?: row?.poster,
                backdrops = backdrops(info["backdrop_path"]),
                durationMs = durationSec?.times(1000),
                rating = xtreamDouble(info["rating"]) ?: row?.rating,
                genres = splitGenres(xtreamString(info["genre"]) ?: row?.genre),
                directors = splitNames(xtreamString(info["director"])),
                cast = splitNames(xtreamString(info["cast"]) ?: xtreamString(info["actors"])).take(30),
                countries = splitNames(xtreamString(info["country"])),
                contentRating = xtreamString(info["mpaa_rating"]) ?: xtreamString(info["age"]),
                trailerYoutubeId = xtreamString(info["youtube_trailer"]),
                tmdbId = xtreamString(info["tmdb_id"]),
                categoryId = xtreamString(movieData["category_id"]) ?: row?.categoryId,
                extension = xtreamString(movieData["container_extension"]) ?: row?.extension ?: "mp4",
                progress = progress,
            ),
        )
    }

    /** A series' details (`get_series_info`, cached 30 min) with its seasons and watched counts. */
    suspend fun series(sourceId: String, itemId: String): IptvResult<IptvSeriesDetail> {
        val seriesId = when (val parsed = IptvItemId.parse(itemId)) {
            is IptvItemId.Series -> parsed.seriesId
            is IptvItemId.Season -> parsed.seriesId
            else -> return IptvResult.Failed(IptvError.Invalid("not a series"))
        }
        val source = sourceOf(sourceId) ?: return IptvResult.Failed(IptvError.Invalid("unknown source"))
        val row = withContext(io) { store.vodRow(sourceId, IptvGroupKind.SERIES, seriesId) }
        val fetched = providerCall { seriesData(source, seriesId) }
        val data = (fetched as? IptvResult.Ok)?.value
        if (row == null && data == null) return (fetched as? IptvResult.Failed) ?: IptvResult.Failed(IptvError.Invalid("unknown series"))
        val info = data?.get("info") as? JsonObject ?: JsonObject(emptyMap())
        val bySeason = episodesBySeason(data)
        val ids = bySeason.mapValues { (_, list) -> list.mapNotNull { e -> xtreamString(e["id"])?.let { "e$seriesId.$it" } } }
        val progress = withContext(io) { store.progressFor(sourceId, ids.values.flatten()) }
        val seasonMeta = ((data?.get("seasons") as? JsonArray) ?: JsonArray(emptyList()))
            .mapNotNull { it as? JsonObject }.associateBy { xtreamLong(it["season_number"])?.toInt() ?: -1 }
        val seasons = bySeason.keys.sorted().map { n ->
            val meta = seasonMeta[n]
            val seasonIds = ids[n].orEmpty()
            IptvSeason(
                number = n,
                name = meta?.let { xtreamString(it["name"]) },
                overview = meta?.let { xtreamString(it["overview"]) },
                cover = meta?.let { xtreamString(it["cover_big"]) ?: xtreamString(it["cover"]) } ?: xtreamString(info["cover"]),
                episodeCount = seasonIds.size,
                watchedCount = seasonIds.count { progress[it]?.watched == true },
            )
        }
        val release = xtreamString(info["releaseDate"]) ?: xtreamString(info["release_date"])
        return IptvResult.Ok(
            IptvSeriesDetail(
                sourceId = sourceId,
                itemId = "s$seriesId",
                seriesId = seriesId,
                title = xtreamString(info["name"]) ?: row?.name ?: seriesId,
                plot = xtreamString(info["plot"]) ?: row?.plot,
                year = yearOf(release) ?: row?.year,
                releaseDate = release,
                poster = xtreamString(info["cover"]) ?: row?.poster,
                backdrops = backdrops(info["backdrop_path"]),
                rating = xtreamDouble(info["rating"]) ?: row?.rating,
                genres = splitGenres(xtreamString(info["genre"]) ?: row?.genre),
                directors = splitNames(xtreamString(info["director"])),
                cast = splitNames(xtreamString(info["cast"])).take(30),
                trailerYoutubeId = xtreamString(info["youtube_trailer"]),
                tmdbId = xtreamString(info["tmdb"]) ?: xtreamString(info["tmdb_id"]),
                categoryId = xtreamString(info["category_id"]) ?: row?.categoryId,
                seasons = seasons,
                episodeCount = ids.values.sumOf { it.size },
                watchedCount = progress.values.count { it.watched },
            ),
        )
    }

    /** Episodes of a series ([seriesItemId] `s<id>` or `s<id>.<season>`), optionally one season, in order. */
    suspend fun episodes(sourceId: String, seriesItemId: String, season: Int? = null): IptvResult<List<IptvEpisode>> {
        val parsed = IptvItemId.parse(seriesItemId)
        val (seriesId, onlySeason) = when (parsed) {
            is IptvItemId.Series -> parsed.seriesId to season
            is IptvItemId.Season -> parsed.seriesId to (season ?: parsed.season)
            else -> return IptvResult.Failed(IptvError.Invalid("not a series"))
        }
        val source = sourceOf(sourceId) ?: return IptvResult.Failed(IptvError.Invalid("unknown source"))
        val fetched = providerCall { seriesData(source, seriesId) }
        if (fetched is IptvResult.Failed) return fetched
        val data = (fetched as IptvResult.Ok).value ?: return IptvResult.Ok(emptyList())
        val info = data["info"] as? JsonObject ?: JsonObject(emptyMap())
        val seriesTitle = xtreamString(info["name"])
        val cover = xtreamString(info["cover"])
        val bySeason = episodesBySeason(data)
        val numbers = (if (onlySeason == null) bySeason.keys.toList() else listOf(onlySeason)).sorted()
        val rows = numbers.flatMap { n -> bySeason[n].orEmpty().map { n to it } }
        val ids = rows.mapNotNull { (_, r) -> xtreamString(r["id"])?.let { "e$seriesId.$it" } }
        val progress = withContext(io) { store.progressFor(sourceId, ids) }
        return IptvResult.Ok(
            rows.mapNotNull { (n, r) ->
                val episodeId = xtreamString(r["id"]) ?: return@mapNotNull null
                val id = "e$seriesId.$episodeId"
                val epInfo = r["info"] as? JsonObject ?: JsonObject(emptyMap())
                val p = progress[id]
                val durationSec = xtreamLong(epInfo["duration_secs"]) ?: durationText(xtreamString(epInfo["duration"]))
                val number = xtreamLong(r["episode_num"])?.toInt()
                IptvEpisode(
                    sourceId = sourceId,
                    itemId = id,
                    seriesId = seriesId,
                    episodeId = episodeId,
                    season = n,
                    number = number,
                    title = xtreamString(r["title"]) ?: "Episode ${number ?: 0}",
                    seriesTitle = seriesTitle,
                    plot = xtreamString(epInfo["plot"]),
                    thumb = xtreamString(epInfo["movie_image"]) ?: cover,
                    airDate = xtreamString(epInfo["releasedate"]) ?: xtreamString(epInfo["air_date"]),
                    durationMs = durationSec?.times(1000) ?: p?.durationMs?.takeIf { it > 0 },
                    rating = xtreamDouble(epInfo["rating"]),
                    extension = xtreamString(r["container_extension"]) ?: "mp4",
                    progress = p,
                )
            },
        )
    }

    /**
     * Save playback progress of a movie or episode. Under 10 s nothing is
     * saved; at 90 % or more it counts as watched (position reset to 0).
     */
    suspend fun saveProgress(sourceId: String, itemId: String, positionMs: Long, durationMs: Long, meta: Map<String, String> = emptyMap()) {
        val parsed = IptvItemId.parse(itemId)
        if (parsed !is IptvItemId.Movie && parsed !is IptvItemId.Episode) return
        if (positionMs < 10_000) return
        withContext(io) {
            val existing = store.progress(sourceId, itemId)
            val finished = durationMs > 0 && positionMs >= durationMs * WATCHED_THRESHOLD
            store.saveProgress(
                IptvProgress(
                    sourceId = sourceId,
                    itemId = itemId,
                    positionMs = if (finished) 0 else positionMs,
                    durationMs = durationMs,
                    watched = finished,
                    updatedAtMs = nowMs(),
                    meta = meta.ifEmpty { existing?.meta.orEmpty() },
                ),
            )
        }
    }

    /** Mark a movie or episode watched (or not: progress removed). */
    suspend fun setWatched(sourceId: String, itemId: String, watched: Boolean, durationMs: Long = 0, meta: Map<String, String> = emptyMap()) {
        withContext(io) {
            if (watched) {
                store.saveProgress(IptvProgress(sourceId, itemId, 0, durationMs, true, nowMs(), meta))
            } else {
                store.deleteProgress(sourceId, itemId)
            }
        }
        bump()
    }

    suspend fun progress(sourceId: String, itemId: String): IptvProgress? = withContext(io) { store.progress(sourceId, itemId) }

    /** Started, unfinished movies and episodes of the profile's sources, most recent first. */
    suspend fun continueWatching(limit: Int = 20): List<IptvProgress> = withContext(io) {
        enabledSources().filter { it.config.hasVod }.flatMap { store.inProgress(it.id, limit) }
            .sortedByDescending { it.updatedAtMs }.take(limit)
    }

    suspend fun removeFromContinueWatching(sourceId: String, itemId: String) {
        withContext(io) { store.deleteProgress(sourceId, itemId) }
        bump()
    }

    // =========================================================================
    // Reminders
    // =========================================================================

    /** Future reminders of the profile's sources, soonest first. */
    suspend fun reminders(): List<IptvReminder> = withContext(io) {
        val now = nowMs() / 1000
        _sources.value.flatMap { s ->
            store.pruneReminders(s.id, now - 6 * 3600)
            store.reminders(s.id, now - 3600)
        }.sortedBy { it.startSec }
    }

    /**
     * Future reminders of every **other** profile's sources on the device: a
     * profile switch (or a restart into another profile) cancels their system
     * alarms, which only the store still knows about.
     */
    suspend fun remindersOutsideScope(): List<IptvReminder> = withContext(io) {
        val active = _scope.value?.key
        store.allSources().filter { it.scopeKey != active }.flatMap { store.reminders(it.id) }
    }

    /** Add or remove a reminder for a programme; true when it is now set. */
    suspend fun toggleReminder(sourceId: String, channelId: String, programme: IptvProgramme, channelName: String? = null): Boolean {
        val set = withContext(io) {
            val exists = store.reminders(sourceId).any { it.channelId == channelId && it.startSec == programme.startSec }
            if (exists) {
                store.removeReminder(sourceId, channelId, programme.startSec)
                false
            } else {
                store.addReminder(IptvReminder(sourceId, channelId, programme.startSec, programme.stopSec, programme.title, channelName))
                true
            }
        }
        bump()
        return set
    }

    suspend fun removeReminder(sourceId: String, channelId: String, startSec: Long) {
        withContext(io) { store.removeReminder(sourceId, channelId, startSec) }
        bump()
    }

    // =========================================================================
    // Recordings (data; the recorder writes the files)
    // =========================================================================

    /**
     * Recordings of the profile's sources, newest first. While the parental
     * lock is on, recordings of channels in a locked group are left out (like
     * the channels themselves); they come back once unlocked.
     */
    suspend fun recordings(): List<IptvRecording> = withContext(io) {
        _sources.value.flatMap { source ->
            val rows = store.recordings(source.id)
            val locked = lockedNames(source)
            if (locked.isEmpty()) rows else rows.filter { !channelInLockedGroup(source.id, it.channelId, locked) }
        }.sortedByDescending { it.startSec }
    }

    private fun channelInLockedGroup(sourceId: String, channelId: String, locked: Set<String>): Boolean {
        val group = store.channel(sourceId, channelId)?.group ?: return false
        return group in locked
    }

    /**
     * True when [channelId]'s group is locked and the parental lock is on: the
     * players refuse to play it (also when opened directly from a reminder,
     * search hit or recording) until the PIN unlocks locked groups.
     */
    suspend fun isChannelLocked(sourceId: String, channelId: String): Boolean {
        if (_parentalUnlocked.value) return false
        val source = sourceOf(sourceId) ?: return false
        val locked = source.config.lockedGroups.toSet()
        if (locked.isEmpty()) return false
        return try {
            withContext(io) { channelInLockedGroup(sourceId, channelId, locked) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            IptvLog.w("lock check failed (${IptvRedactor.describe(e)})")
            true
        }
    }

    suspend fun recording(id: String): IptvRecording? = withContext(io) { store.recording(id) }

    /**
     * Book a programme. A channel + start already booked (scheduled or
     * recording) is returned as is.
     */
    suspend fun scheduleRecording(
        sourceId: String,
        channelId: String,
        programme: IptvProgramme,
        channelName: String? = null,
        ruleId: String? = null,
    ): IptvRecording {
        val result = withContext(io) {
            store.recordings(sourceId).firstOrNull {
                it.channelId == channelId && it.startSec == programme.startSec &&
                    (it.state == IptvRecordingState.SCHEDULED || it.state == IptvRecordingState.RECORDING)
            } ?: IptvRecording(
                id = UUID.randomUUID().toString(),
                sourceId = sourceId,
                channelId = channelId,
                channelName = channelName,
                title = programme.title,
                startSec = programme.startSec,
                stopSec = programme.stopSec,
                state = IptvRecordingState.SCHEDULED,
                ruleId = ruleId,
                episode = programme.episode ?: programme.subTitle,
            ).also { store.putRecording(it) }
        }
        bump()
        return result
    }

    /** Insert or update a recording row (the recorder reports state, path, bytes, error). */
    suspend fun putRecording(recording: IptvRecording) {
        withContext(io) { store.putRecording(recording) }
        bump()
    }

    /** Cancel a scheduled recording (kept as cancelled so a rule does not book it again). */
    suspend fun cancelRecording(id: String) {
        withContext(io) {
            val r = store.recording(id) ?: return@withContext
            if (r.state == IptvRecordingState.SCHEDULED || r.state == IptvRecordingState.RECORDING) {
                store.putRecording(r.copy(state = IptvRecordingState.CANCELLED))
            }
        }
        bump()
    }

    /** Delete a recording row and its file. */
    suspend fun deleteRecording(id: String) {
        withContext(io) {
            store.recording(id)?.path?.let { runCatching { File(it).delete() } }
            store.deleteRecording(id)
        }
        bump()
    }

    /** The file a new recording should write to. */
    fun recordingFile(recordingId: String): File = File(recordingsDir, "$recordingId.ts")

    suspend fun rules(): List<IptvRecordingRule> = withContext(io) { _sources.value.flatMap { store.rules(it.id) } }

    /** Create or edit a series rule (expansion into recordings is the recorder's job). */
    suspend fun saveRule(rule: IptvRecordingRule) {
        withContext(io) { store.putRule(rule) }
        bump()
    }

    fun newRule(sourceId: String, title: String, channelId: String, channelName: String?, anyChannel: Boolean = false, newOnly: Boolean = false, keepLast: Int = 0) =
        IptvRecordingRule(UUID.randomUUID().toString(), sourceId, title, channelId, channelName, anyChannel, newOnly, keepLast, nowMs() / 1000)

    /** Delete a rule: its scheduled airings are cancelled, finished recordings stay. */
    suspend fun deleteRule(id: String) {
        withContext(io) {
            for (source in _sources.value) {
                for (r in store.recordings(source.id)) {
                    if (r.ruleId == id && r.state == IptvRecordingState.SCHEDULED) store.putRecording(r.copy(state = IptvRecordingState.CANCELLED))
                }
            }
            store.deleteRule(id)
        }
        bump()
    }

    /** Programmes titled [title] (case-insensitive) from now on, raw times: for rule expansion. */
    suspend fun programmesTitled(sourceId: String, title: String): List<IptvProgramme> =
        withContext(io) { store.programmesTitled(sourceId, title.lowercase(), nowMs() / 1000) }

    companion object {
        /** Seconds behind now that still count as live. */
        const val LIVE_EDGE_SLACK_MS = 45_000L
        const val WATCHED_THRESHOLD = 0.9
        const val DETAIL_FRESH_MS = 30 * 60_000L

        /** [IptvError.Unknown] detail of a source or PIN the device could not store. */
        const val STORAGE_ERROR = "storage"
        private const val PIN_KEY = "parental_pin"

        private fun yearOf(date: String?): Int? = date?.takeIf { it.length >= 4 }?.substring(0, 4)?.toIntOrNull()

        /** `01:30:00` / `90:00` / `90` (minutes) → seconds. */
        internal fun durationText(text: String?): Long? {
            if (text.isNullOrBlank()) return null
            val parts = text.split(':').map { it.trim().toLongOrNull() ?: return null }
            if (parts.isEmpty()) return null
            val seconds = parts.fold(0L) { acc, p -> acc * 60 + p }
            return if (parts.size == 1) seconds * 60 else seconds
        }

        private fun backdrops(raw: JsonElement?): List<String> = when (raw) {
            is JsonArray -> raw.mapNotNull { xtreamString(it) }
            else -> listOfNotNull(xtreamString(raw))
        }

        private fun splitGenres(raw: String?): List<String> =
            raw?.split(',', '/', '|')?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct() ?: emptyList()

        private fun splitNames(raw: String?): List<String> =
            raw?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

        /** Episodes by season: `episodes` keyed by season, or a list of lists. Sorted by episode number. */
        internal fun episodesBySeason(data: JsonObject?): Map<Int, List<JsonObject>> {
            val out = LinkedHashMap<Int, MutableList<JsonObject>>()
            fun addAll(list: JsonElement?, fallbackSeason: Int?) {
                (list as? JsonArray)?.forEach { e ->
                    val row = e as? JsonObject ?: return@forEach
                    val season = xtreamLong(row["season"])?.toInt() ?: fallbackSeason ?: 1
                    out.getOrPut(season) { ArrayList() } += row
                }
            }
            when (val raw = data?.get("episodes")) {
                is JsonObject -> raw.forEach { (k, v) -> addAll(v, k.toIntOrNull()) }
                is JsonArray -> raw.forEach { addAll(it, null) }
                else -> Unit
            }
            out.values.forEach { list -> list.sortBy { xtreamLong(it["episode_num"]) ?: 0 } }
            return out
        }
    }
}

/** IPTV PIN hashing: salted PBKDF2 (`v1$<alg>$<iterations>$<salt hex>$<hash hex>`). */
internal object PinHash {
    private const val ITERATIONS = 40_000

    private fun algorithm(): String = runCatching {
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        "PBKDF2WithHmacSHA256"
    }.getOrDefault("PBKDF2WithHmacSHA1")

    private fun derive(pin: String, salt: ByteArray, iterations: Int, alg: String): ByteArray {
        val spec: KeySpec = PBEKeySpec(pin.toCharArray(), salt, iterations, 256)
        return SecretKeyFactory.getInstance(alg).generateSecret(spec).encoded
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun hash(pin: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val alg = algorithm()
        return listOf("v1", alg, "$ITERATIONS", hex(salt), hex(derive(pin, salt, ITERATIONS, alg))).joinToString("$")
    }

    fun verify(pin: String, stored: String): Boolean {
        val parts = stored.split('$')
        if (parts.size != 5 || parts[0] != "v1") return false
        val iterations = parts[2].toIntOrNull() ?: return false
        val expected = unhex(parts[4])
        val actual = runCatching { derive(pin, unhex(parts[3]), iterations, parts[1]) }.getOrNull() ?: return false
        return java.security.MessageDigest.isEqual(expected, actual)
    }
}
