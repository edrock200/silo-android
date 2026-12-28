package org.siloserver.silo.common.iptv.sync

import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.siloserver.silo.common.iptv.IptvChannel
import org.siloserver.silo.common.iptv.IptvGroup
import org.siloserver.silo.common.iptv.IptvGroupKind
import org.siloserver.silo.common.iptv.IptvGuideState
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvRedactor
import org.siloserver.silo.common.iptv.IptvSource
import org.siloserver.silo.common.iptv.IptvSyncPhase
import org.siloserver.silo.common.iptv.IptvVodRow
import org.siloserver.silo.common.iptv.live.IptvCatchupMode
import org.siloserver.silo.common.iptv.parse.IptvEpgMatch
import org.siloserver.silo.common.iptv.parse.IptvEpgMatcher
import org.siloserver.silo.common.iptv.parse.M3uEntry
import org.siloserver.silo.common.iptv.parse.M3uStreamParser
import org.siloserver.silo.common.iptv.parse.XmltvStreamParser
import org.siloserver.silo.common.iptv.parse.normaliseChannelName
import org.siloserver.silo.common.iptv.store.IptvEpgChannelRow
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.xtream.XtreamAccount
import org.siloserver.silo.common.iptv.xtream.XtreamApi
import org.siloserver.silo.common.iptv.xtream.XtreamAuthException
import org.siloserver.silo.common.iptv.xtream.XtreamCategory
import org.siloserver.silo.common.iptv.xtream.XtreamRequestException
import org.siloserver.silo.common.iptv.xtream.xtreamBool
import org.siloserver.silo.common.iptv.xtream.xtreamDouble
import org.siloserver.silo.common.iptv.xtream.xtreamLong
import org.siloserver.silo.common.iptv.xtream.xtreamString

/** Source meta keys (`source_meta`). */
object IptvMetaKeys {
    /** The playlist header's guide addresses (newline separated). */
    const val HEADER_EPG = "header_epg"

    /** The last Xtream account answer ([XtreamAccount] JSON). */
    const val ACCOUNT = "xtream_account"

    /** How the last guide refresh went for the source's own guide ([IptvGuideState] JSON). */
    const val GUIDE_STATE = "guide_state"
}

/**
 * Imports a source's playlist, guide and VOD into the [IptvStore] (port of
 * `iptv_sync_worker.dart`). Everything streams: playlists line by line, guides
 * as XML events, Xtream lists element by element, written in batches into
 * staging tables and swapped in by one transaction. A failed import never
 * commits, so the old data stays.
 */
class IptvSyncWorker(
    private val store: IptvStore,
    private val http: IptvHttp,
    private val onProgress: (IptvSyncPhase, Int, String?) -> Unit = { _, _, _ -> },
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun progress(phase: IptvSyncPhase, count: Int = 0, message: String? = null) = onProgress(phase, count, message)

    // ---- playlist ------------------------------------------------------------------

    /**
     * Import the channel list (and, for Xtream with [withVod], movies and
     * series; a refresh reads those last: [importVod]). Returns the channels.
     */
    suspend fun importPlaylist(source: IptvSource, withVod: Boolean = true): Int = withContext(Dispatchers.IO) {
        val c = source.config
        IptvRedactor.registerAll(c)
        try {
            val count = if (c.isXtream) importXtream(source, withVod) else importM3u(source)
            store.recordSync(source.id, PLAYLIST_KIND, ok = true, count = count, nowMs = nowMs())
            rematch(source)
            progress(IptvSyncPhase.DONE, count)
            count
        } catch (e: XtreamAuthException) {
            IptvLog.w("playlist refresh refused: ${e.status ?: "login refused"}")
            store.recordSync(source.id, PLAYLIST_KIND, ok = false, error = "login refused", nowMs = nowMs())
            progress(IptvSyncPhase.FAILED, message = "login refused")
            throw IptvSyncException("login refused", authFailed = true)
        } catch (e: XtreamRequestException) {
            IptvLog.w("playlist refresh failed: ${e.message}")
            store.recordSync(source.id, PLAYLIST_KIND, ok = false, error = e.message, nowMs = nowMs())
            progress(IptvSyncPhase.FAILED, message = e.message)
            throw IptvSyncException(e.message)
        } catch (e: IptvSyncException) {
            IptvLog.w("playlist refresh failed: ${e.message}")
            store.recordSync(source.id, PLAYLIST_KIND, ok = false, error = e.message, nowMs = nowMs())
            progress(IptvSyncPhase.FAILED, message = e.message)
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = "unreadable playlist (${e.javaClass.simpleName})"
            IptvLog.w("playlist refresh failed: ${IptvRedactor.describe(e)}")
            store.recordSync(source.id, PLAYLIST_KIND, ok = false, error = message, nowMs = nowMs())
            progress(IptvSyncPhase.FAILED, message = message)
            throw IptvSyncException(message)
        }
    }

    private suspend fun importM3u(source: IptvSource): Int {
        val c = source.config
        val sourceId = source.id
        progress(IptvSyncPhase.PLAYLIST)
        val address = c.playlistAddress
        if (address.isBlank()) throw IptvSyncException("no playlist address")
        var channels = ArrayList<IptvChannel>()
        var movies = ArrayList<IptvVodRow>()
        val groups = LinkedHashMap<String, Int>()
        val movieGroups = LinkedHashMap<String, Int>()
        val seenIds = HashMap<String, Int>()
        var channelCount = 0
        var movieCount = 0
        store.beginChannelImport(sourceId)
        store.beginVodImport(sourceId, IptvGroupKind.MOVIE)
        lateinit var parser: M3uStreamParser
        parser = M3uStreamParser sink@{ entry ->
            if (entry.url.isEmpty()) return@sink
            if (c.m3uMoviesAsVod && looksLikeMovie(entry)) {
                var id = "m${m3uChannelId(entry)}"
                val dup = (seenIds[id] ?: 0) + 1
                seenIds[id] = dup
                if (dup > 1) id = "$id~$dup"
                val group = entry.group
                if (group != null) movieGroups.putIfAbsent(group, movieGroups.size)
                val name = entry.displayName
                val year = YEAR_IN_NAME.find(name)?.groupValues?.get(1)?.toIntOrNull()
                val path = pathOf(entry.url).lowercase()
                val dot = path.lastIndexOf('.')
                movies += IptvVodRow(
                    sourceId = sourceId,
                    kind = IptvGroupKind.MOVIE,
                    id = id,
                    name = name,
                    sortIndex = movieCount++,
                    categoryId = group,
                    poster = entry.tvgLogo,
                    year = year,
                    extension = if (dot < 0 || dot < path.lastIndexOf('/')) null else path.substring(dot + 1),
                    url = entry.url,
                    headers = entry.headers,
                )
                return@sink
            }
            var id = m3uChannelId(entry)
            val dup = (seenIds[id] ?: 0) + 1
            seenIds[id] = dup
            if (dup > 1) id = "$id~$dup"
            val group = entry.group
            if (group != null) groups.putIfAbsent(group, groups.size)
            // The header comes first: its playlist-wide defaults are known here.
            val header = parser.header
            val own = IptvCatchupMode.parse(entry.catchup)
            val useHeader = own == IptvCatchupMode.NONE && header.catchup != null
            channels += IptvChannel(
                sourceId = sourceId,
                id = id,
                name = entry.displayName,
                originalName = entry.displayName,
                playlistNumber = entry.tvgChno,
                sortIndex = channelCount++,
                group = group,
                logo = entry.tvgLogo,
                url = entry.url,
                tvgId = entry.tvgId,
                tvgName = entry.tvgName,
                tvgShiftHours = if (useHeader) entry.tvgShift ?: header.tvgShift else entry.tvgShift,
                catchupMode = if (useHeader) IptvCatchupMode.parse(header.catchup) else own,
                catchupDays = if (useHeader) entry.catchupDays ?: header.catchupDays else entry.catchupDays,
                catchupSource = if (useHeader) entry.catchupSource ?: header.catchupSource else entry.catchupSource,
                radio = entry.isRadio,
                headers = entry.headers,
            )
        }
        try {
            http.open(address, c).use { input ->
                val reader = M3uStreamParser.readerOf(input)
                var lines = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    parser.addLine(line)
                    if (++lines % 4096 == 0) currentCoroutineContext().ensureActive()
                    if (channels.size >= IMPORT_BATCH) {
                        store.stageChannels(sourceId, channels)
                        channels = ArrayList()
                        progress(IptvSyncPhase.PLAYLIST, channelCount)
                    }
                    if (movies.size >= IMPORT_BATCH) {
                        store.stageVod(sourceId, IptvGroupKind.MOVIE, movies)
                        movies = ArrayList()
                    }
                }
            }
            store.stageChannels(sourceId, channels)
            store.stageVod(sourceId, IptvGroupKind.MOVIE, movies)
        } catch (e: Throwable) {
            store.beginChannelImport(sourceId)
            store.beginVodImport(sourceId, IptvGroupKind.MOVIE)
            throw e
        }
        val header = parser.header
        if (channelCount == 0 && movieCount == 0) {
            store.beginChannelImport(sourceId)
            store.beginVodImport(sourceId, IptvGroupKind.MOVIE)
            throw IptvSyncException("the playlist has no channels")
        }
        store.commitChannelImport(
            sourceId,
            groups.map { (name, index) -> IptvGroup(sourceId, IptvGroupKind.LIVE, name, name, index) },
        )
        // Movie files (when asked for) become the Movies library; turning the setting off clears it.
        store.commitVodImport(
            sourceId,
            IptvGroupKind.MOVIE,
            movieGroups.map { (name, index) -> IptvGroup(sourceId, IptvGroupKind.MOVIE, name, name, index) },
        )
        if (c.m3uMoviesAsVod) IptvLog.i("playlist movies=$movieCount categories=${movieGroups.size}")
        store.putSecretMeta(sourceId, IptvMetaKeys.HEADER_EPG, header.epgUrls.takeIf { it.isNotEmpty() }?.joinToString("\n"))
        header.epgUrls.forEach(IptvRedactor::register)
        IptvLog.i("playlist imported channels=$channelCount groups=${groups.size} guides=${header.epgUrls.size}")
        return channelCount
    }

    /** Xtream movies and series on their own (sync kind [VOD_KIND]), after channels and guide. */
    suspend fun importVod(source: IptvSource): Unit = withContext(Dispatchers.IO) {
        val c = source.config
        if (!c.isXtream) return@withContext
        if (!c.includeVod) {
            store.replaceVod(source.id, IptvGroupKind.MOVIE, emptyList(), emptyList())
            store.replaceVod(source.id, IptvGroupKind.SERIES, emptyList(), emptyList())
            store.recordSync(source.id, VOD_KIND, ok = true, nowMs = nowMs())
            return@withContext
        }
        try {
            val total = importXtreamVod(source, http.xtream(c))
            store.recordSync(source.id, VOD_KIND, ok = true, count = total, nowMs = nowMs())
        } catch (e: EmptyVodAnswer) {
            store.recordSync(source.id, VOD_KIND, ok = false, error = e.message, nowMs = nowMs())
            throw IptvSyncException(e.message)
        } catch (e: XtreamAuthException) {
            store.recordSync(source.id, VOD_KIND, ok = false, error = "login refused", nowMs = nowMs())
            throw IptvSyncException("login refused", authFailed = true)
        }
    }

    private suspend fun importXtream(source: IptvSource, withVod: Boolean): Int {
        val c = source.config
        val sourceId = source.id
        progress(IptvSyncPhase.PLAYLIST)
        val api = http.xtream(c)
        val account = api.account()
        store.putMeta(sourceId, IptvMetaKeys.ACCOUNT, json.encodeToString(XtreamAccount.serializer(), account))
        val categories = api.liveCategories()
        val categoryName = categories.associate { it.id to it.name }
        // Groups by name (the channel's `grp`), in the provider's order.
        val groupOrder = LinkedHashMap<String, Int>()
        for (cat in categories) groupOrder.putIfAbsent(cat.name, groupOrder.size)
        var index = 0
        store.beginChannelImport(sourceId)
        try {
            api.forEachRow("get_live_streams", batchSize = IMPORT_BATCH) { rows ->
                val channels = ArrayList<IptvChannel>(rows.size)
                for (row in rows) {
                    val streamId = xtreamString(row["stream_id"]) ?: continue
                    val archive = xtreamBool(row["tv_archive"])
                    val categoryId = xtreamString(row["category_id"])
                    val name = xtreamString(row["name"]) ?: streamId
                    val group = categoryId?.let { categoryName[it] ?: it }
                    if (group != null) groupOrder.putIfAbsent(group, groupOrder.size)
                    channels += IptvChannel(
                        sourceId = sourceId,
                        id = "x$streamId",
                        name = name,
                        originalName = name,
                        playlistNumber = xtreamString(row["num"]),
                        sortIndex = index++,
                        group = group,
                        logo = xtreamString(row["stream_icon"]),
                        tvgId = xtreamString(row["epg_channel_id"]),
                        tvgName = name,
                        catchupMode = if (archive) IptvCatchupMode.XTREAM else IptvCatchupMode.NONE,
                        catchupDays = if (archive) xtreamLong(row["tv_archive_duration"])?.toInt() else null,
                        radio = xtreamString(row["stream_type"]) == "radio_streams",
                        xtreamId = streamId,
                    )
                }
                store.stageChannels(sourceId, channels)
                progress(IptvSyncPhase.PLAYLIST, index)
            }
        } catch (e: Throwable) {
            store.beginChannelImport(sourceId)
            throw e
        }
        if (index == 0) {
            // `[]`, `null` or an empty body: a provider hiccup, not a real empty list. Keep the stored channels.
            store.beginChannelImport(sourceId)
            throw IptvSyncException("the playlist has no channels")
        }
        store.commitChannelImport(
            sourceId,
            groupOrder.map { (name, i) -> IptvGroup(sourceId, IptvGroupKind.LIVE, name, name, i) },
        )
        IptvLog.i("xtream live imported channels=$index categories=${categories.size}")
        if (!withVod) return index
        if (c.includeVod) {
            try {
                importXtreamVod(source, api)
            } catch (e: EmptyVodAnswer) {
                store.recordSync(sourceId, VOD_KIND, ok = false, error = e.message, nowMs = nowMs())
            }
        } else {
            store.replaceVod(sourceId, IptvGroupKind.MOVIE, emptyList(), emptyList())
            store.replaceVod(sourceId, IptvGroupKind.SERIES, emptyList(), emptyList())
        }
        return index
    }

    /** One Xtream VOD list streamed into staging, then swapped in. Optional: a failure keeps the stored rows. */
    private suspend fun importVodList(
        source: IptvSource,
        kind: IptvGroupKind,
        categories: () -> List<XtreamCategory>,
        action: String,
        api: XtreamApi,
        emptyVodKept: MutableSet<IptvGroupKind>,
        map: (JsonObject, Int) -> IptvVodRow?,
    ): Int? {
        val sourceId = source.id
        store.beginVodImport(sourceId, kind)
        try {
            val cats = categories()
            var count = 0
            api.forEachRow(action, batchSize = IMPORT_BATCH) { rows ->
                val mapped = ArrayList<IptvVodRow>(rows.size)
                for (row in rows) {
                    val r = map(row, count) ?: continue
                    mapped += r
                    count++
                }
                store.stageVod(sourceId, kind, mapped)
                progress(if (kind == IptvGroupKind.MOVIE) IptvSyncPhase.MOVIES else IptvSyncPhase.SERIES, count)
            }
            if (count == 0 && store.vodCount(sourceId, kind) > 0) {
                // An empty answer must not wipe a library that was there: keep it and report the refresh as failed.
                store.beginVodImport(sourceId, kind)
                IptvLog.w("xtream ${kind.id} answered no rows; the stored ones are kept")
                emptyVodKept += kind
                return null
            }
            store.commitVodImport(sourceId, kind, cats.mapIndexed { i, cat -> IptvGroup(sourceId, kind, cat.id, cat.name, i) })
            return count
        } catch (e: XtreamAuthException) {
            store.beginVodImport(sourceId, kind)
            throw e
        } catch (e: CancellationException) {
            store.beginVodImport(sourceId, kind)
            throw e
        } catch (e: Exception) {
            // Movies and series are optional: a provider without them must not fail the refresh.
            store.beginVodImport(sourceId, kind)
            IptvLog.w("xtream ${kind.id} not imported (${(e as? XtreamRequestException)?.message ?: e.javaClass.simpleName})")
            return null
        }
    }

    private suspend fun importXtreamVod(source: IptvSource, api: XtreamApi): Int {
        val sourceId = source.id
        // Kinds whose list came back empty while rows were stored (kept; reported as a VOD sync error).
        val emptyVodKept = HashSet<IptvGroupKind>()
        progress(IptvSyncPhase.MOVIES)
        val movies = importVodList(source, IptvGroupKind.MOVIE, api::vodCategories, "get_vod_streams", api, emptyVodKept) { row, i ->
            val id = xtreamString(row["stream_id"]) ?: return@importVodList null
            IptvVodRow(
                sourceId = sourceId,
                kind = IptvGroupKind.MOVIE,
                id = id,
                name = xtreamString(row["name"]) ?: id,
                sortIndex = i,
                categoryId = xtreamString(row["category_id"]),
                poster = xtreamString(row["stream_icon"]),
                rating = xtreamDouble(row["rating"]),
                year = yearOf(row),
                added = xtreamLong(row["added"]),
                extension = xtreamString(row["container_extension"]),
                plot = xtreamString(row["plot"]),
                genre = xtreamString(row["genre"]),
            )
        }
        if (movies != null) IptvLog.i("xtream movies imported=$movies")
        progress(IptvSyncPhase.SERIES)
        val series = importVodList(source, IptvGroupKind.SERIES, api::seriesCategories, "get_series", api, emptyVodKept) { row, i ->
            val id = xtreamString(row["series_id"]) ?: return@importVodList null
            IptvVodRow(
                sourceId = sourceId,
                kind = IptvGroupKind.SERIES,
                id = id,
                name = xtreamString(row["name"]) ?: id,
                sortIndex = i,
                categoryId = xtreamString(row["category_id"]),
                poster = xtreamString(row["cover"]),
                rating = xtreamDouble(row["rating"]),
                year = yearOf(row),
                added = xtreamLong(row["last_modified"]),
                plot = xtreamString(row["plot"]),
                genre = xtreamString(row["genre"]),
            )
        }
        if (series != null) IptvLog.i("xtream series imported=$series")
        val total = (movies ?: 0) + (series ?: 0)
        if (emptyVodKept.isNotEmpty()) {
            val what = emptyVodKept.sortedBy { it.ordinal }.joinToString(" and ") { if (it == IptvGroupKind.MOVIE) "movies" else "series" }
            throw EmptyVodAnswer("the provider listed no $what; the stored ones are kept")
        }
        return total
    }

    // ---- guide ---------------------------------------------------------------------

    /** Every guide address of [source]: the user's, then the source's own. */
    fun guideUrls(source: IptvSource): List<String> {
        val c = source.config
        val urls = ArrayList(c.epgUrls)
        if (c.useSourceEpg) urls += ownGuideUrls(source)
        val seen = HashSet<String>()
        return urls.map { it.trim() }.filter { it.isNotEmpty() && seen.add(it) }
    }

    private fun ownGuideUrls(source: IptvSource): List<String> {
        val c = source.config
        if (!c.useSourceEpg) return emptyList()
        if (c.isXtream) return listOf(http.xtream(c).xmltvUrl())
        return store.secretMeta(source.id, IptvMetaKeys.HEADER_EPG)?.split('\n')?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: emptyList()
    }

    private fun putGuideState(sourceId: String, state: IptvGuideState) =
        store.putMeta(sourceId, IptvMetaKeys.GUIDE_STATE, json.encodeToString(IptvGuideState.serializer(), state))

    /**
     * Import every guide of [source]: only the configured window, only guide
     * channels some playlist channel can use, a guide channel covered by an
     * earlier guide skipped. Returns the programmes stored. If every guide
     * fails the previous guide stays.
     */
    suspend fun importEpg(source: IptvSource): Int = withContext(Dispatchers.IO) {
        val c = source.config
        val sourceId = source.id
        IptvRedactor.registerAll(c)
        val urls = guideUrls(source)
        val ownUrls = ownGuideUrls(source).toSet()
        if (urls.isEmpty()) {
            store.recordSync(sourceId, EPG_KIND, ok = true, count = 0, nowMs = nowMs())
            putGuideState(sourceId, IptvGuideState("none"))
            IptvLog.i("guide: no guide address")
            return@withContext 0
        }
        urls.forEach(IptvRedactor::register)
        var ownOutcome: String? = null
        var ownError: String? = null
        var ownProgrammes = 0
        progress(IptvSyncPhase.GUIDE)
        val wantedIds = HashSet<String>()
        val wantedNames = HashSet<String>()
        store.forEachChannelGuideKey(sourceId) { ch ->
            for (id in listOf(ch.tvgId, ch.manualEpgId)) if (!id.isNullOrEmpty()) wantedIds += id.lowercase()
            for (name in listOf(ch.tvgName, ch.originalName, ch.name)) {
                if (name == null) continue
                val norm = normaliseChannelName(name)
                if (norm.isNotEmpty()) wantedNames += norm
            }
        }
        val now = nowMs() / 1000
        val from = now - c.epgPastDays.coerceIn(0, 14) * 86_400L
        val to = now + c.epgFutureDays.coerceIn(1, 14) * 86_400L

        var guideChannelRows = ArrayList<IptvEpgChannelRow>()
        store.beginEpgChannelImport(sourceId)
        store.beginProgrammeImport(sourceId)
        val coveredByEarlier = HashSet<String>()
        var stored = 0
        var failures = 0
        var lastError: String? = null
        for ((u, url) in urls.withIndex()) {
            val kept = HashSet<String>()
            val coveredHere = HashSet<String>()
            var channelsSeen = 0
            var programmesSeen = 0
            val buffer = ArrayList<IptvProgramme>(PROGRAMME_BATCH)
            fun flush() {
                if (buffer.isNotEmpty()) {
                    store.stageProgrammes(sourceId, buffer)
                    buffer.clear()
                }
                if (guideChannelRows.isNotEmpty()) {
                    store.stageEpgChannels(sourceId, guideChannelRows)
                    guideChannelRows = ArrayList()
                }
            }
            val parser = XmltvStreamParser(
                onChannel = { channel ->
                    channelsSeen++
                    val norms = channel.displayNames.map(::normaliseChannelName)
                    val wanted = channel.id.lowercase() in wantedIds || norms.any { it in wantedNames }
                    channel.displayNames.forEachIndexed { i, name ->
                        guideChannelRows += IptvEpgChannelRow(channel.id, name, norms[i], channel.icon)
                    }
                    if (channel.displayNames.isEmpty()) guideChannelRows += IptvEpgChannelRow(channel.id, channel.id, "", channel.icon)
                    if (wanted && channel.id !in coveredByEarlier) kept += channel.id
                    if (guideChannelRows.size >= IMPORT_BATCH) flush()
                },
                keepProgramme = { channel, start, stop ->
                    when {
                        stop < from || start > to -> false
                        channel in kept -> true
                        // A guide that lists programmes before its channels: by id only.
                        else -> channelsSeen == 0 && channel.lowercase() in wantedIds && channel !in coveredByEarlier
                    }
                },
                onProgramme = { p ->
                    coveredHere += p.channel
                    programmesSeen++
                    buffer += IptvProgramme(
                        epgChannelId = p.channel,
                        startSec = p.start,
                        stopSec = p.stop,
                        title = p.title,
                        subTitle = p.subTitle,
                        description = p.description,
                        category = p.category,
                        icon = p.icon,
                        episode = p.episode,
                        season = p.season,
                        episodeNumber = p.episodeNumber,
                        rating = p.rating,
                        year = p.year,
                        isNew = p.isNew,
                    )
                    if (buffer.size >= PROGRAMME_BATCH) {
                        flush()
                        progress(IptvSyncPhase.GUIDE, stored + programmesSeen)
                    }
                },
            )
            try {
                currentCoroutineContext().ensureActive()
                http.open(url, c).use { parser.parse(it) }
                flush()
                stored += parser.programmes
                coveredByEarlier += coveredHere
                if (url in ownUrls) {
                    ownProgrammes += parser.programmes
                    ownOutcome = if (ownProgrammes > 0 || ownOutcome == "ok") "ok" else "empty"
                }
                IptvLog.i(
                    "guide ${u + 1}/${urls.size} read channels=${parser.channels} programmes=${parser.programmes} skipped=${parser.skipped}",
                )
            } catch (e: CancellationException) {
                store.beginProgrammeImport(sourceId)
                store.beginEpgChannelImport(sourceId)
                throw e
            } catch (e: Exception) {
                failures++
                lastError = (e as? IptvSyncException)?.message ?: "unreadable guide (${e.javaClass.simpleName})"
                IptvLog.w("guide ${u + 1}/${urls.size} failed: $lastError")
                if (url in ownUrls && ownOutcome != "ok") {
                    ownOutcome = "failed"
                    ownError = lastError
                }
            }
        }
        val own = if (ownUrls.isEmpty()) "none" else ownOutcome ?: "failed"
        putGuideState(sourceId, IptvGuideState(own, ownError, ownProgrammes))
        if (c.isXtream && own != "ok") IptvLog.i("xtream guide $own; channels read their guide from the provider when shown")
        if (failures == urls.size) {
            store.beginProgrammeImport(sourceId)
            store.beginEpgChannelImport(sourceId)
            store.recordSync(sourceId, EPG_KIND, ok = false, error = lastError, nowMs = nowMs())
            progress(IptvSyncPhase.FAILED, message = lastError)
            throw IptvSyncException(lastError ?: "guide failed")
        }
        val total = store.commitProgrammeImport(sourceId)
        store.commitEpgChannelImport(sourceId)
        rematch(source)
        store.recordSync(sourceId, EPG_KIND, ok = true, count = total, error = if (failures == 0) null else lastError, nowMs = nowMs())
        IptvLog.i("guide imported programmes=$total from ${urls.size - failures}/${urls.size} guides")
        progress(IptvSyncPhase.DONE, total)
        total
    }

    /** Match every channel to a guide channel and store the result. */
    fun rematch(source: IptvSource) {
        progress(IptvSyncPhase.MATCHING)
        val guide = store.epgChannels(source.id)
        val matcher = IptvEpgMatcher(guide.names.keys, guide.byNorm)
        val updates = HashMap<String, String?>()
        var byId = 0
        var byName = 0
        store.forEachChannelGuideKey(source.id) { ch ->
            val (id, how) = matcher.match(tvgId = ch.tvgId, tvgName = ch.tvgName, title = ch.originalName)
            // Xtream's own guide id stays while no guide has been read.
            updates[ch.id] = id ?: if (guide.names.isEmpty()) ch.tvgId else null
            if (how == IptvEpgMatch.TVG_ID) byId++
            if (how == IptvEpgMatch.NAME) byName++
        }
        if (updates.isEmpty()) return
        store.setChannelEpgIds(source.id, updates)
        IptvLog.i("guide matching channels=${updates.size} by_id=$byId by_name=$byName")
    }

    /** Movies or series answered no rows while some were stored: they are kept and the VOD refresh counts as failed. */
    private class EmptyVodAnswer(override val message: String) : Exception(message)

    companion object {
        const val PLAYLIST_KIND = "playlist"
        const val EPG_KIND = "epg"
        const val VOD_KIND = "vod"

        /** Rows written per batch while a list imports. */
        const val IMPORT_BATCH = 2000
        const val PROGRAMME_BATCH = 5000

        private val MOVIE_EXTENSIONS = setOf(
            "mp4", "mkv", "avi", "mov", "m4v", "wmv", "flv", "webm", "mpg", "mpeg", "divx", "ogv", "3gp",
        )
        private val MOVIE_GROUP = Regex("""\b(movies?|vod|films?|series|cinema)\b""", RegexOption.IGNORE_CASE)
        private val YEAR_IN_NAME = Regex("""[(\[]((?:19|20)\d{2})[)\]]\s*$""")
        private val YEAR_IN_PARENS = Regex("""\((\d{4})\)""")

        private fun pathOf(url: String): String {
            val noQuery = url.substringBefore('?').substringBefore('#')
            return if (noQuery.contains("://")) "/" + noQuery.substringAfter("://").substringAfter('/', "") else noQuery
        }

        /**
         * A stable id for a playlist entry: favourites and the user's changes
         * are keyed by it, so it survives refreshes while name, guide id and
         * group stay (addresses often carry rotating tokens).
         */
        fun m3uChannelId(entry: M3uEntry): String {
            val basis = "${entry.group.orEmpty()}\n${entry.displayName}\n${entry.tvgId.orEmpty()}"
            val digest = MessageDigest.getInstance("SHA-1").digest(basis.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.substring(0, 16)
        }

        /**
         * Whether an entry looks like a movie file ("Treat movie files as
         * movies"): a video-file address, or a Movies/VOD/Series group whose
         * address is not a live stream. Entries with catch-up stay channels.
         */
        fun looksLikeMovie(entry: M3uEntry): Boolean {
            if (entry.catchup != null || entry.catchupSource != null) return false
            val path = pathOf(entry.url).lowercase()
            val dot = path.lastIndexOf('.')
            val ext = if (dot < 0 || dot < path.lastIndexOf('/')) "" else path.substring(dot + 1)
            if (ext in MOVIE_EXTENSIONS) return true
            if (ext == "ts" || ext == "m3u8" || path.contains("/live/")) return false
            val group = entry.group ?: return false
            return MOVIE_GROUP.containsMatchIn(group)
        }

        private fun yearOf(row: JsonObject): Int? {
            val direct = xtreamLong(row["year"])?.toInt()
            if (direct != null && direct > 1800) return direct
            val release = xtreamString(row["releaseDate"]) ?: xtreamString(row["release_date"])
            if (release != null && release.length >= 4) return release.substring(0, 4).toIntOrNull()
            val name = xtreamString(row["name"]) ?: return null
            return YEAR_IN_PARENS.find(name)?.groupValues?.get(1)?.toIntOrNull()
        }
    }
}

/**
 * One refresh, in order: live channels, then the guide, then (Xtream) movies
 * and series. Each step is caught and recorded on its own; a failed step does
 * not stop the next. Returns the first error message, or null.
 */
suspend fun runIptvRefreshSteps(worker: IptvSyncWorker, source: IptvSource, playlist: Boolean, guide: Boolean, vod: Boolean): String? {
    var error: String? = null
    suspend fun step(run: suspend () -> Unit) {
        try {
            run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IptvSyncException) {
            if (error == null) error = e.message
        } catch (e: Exception) {
            if (error == null) error = "refresh failed (${e.javaClass.simpleName})"
        }
    }
    if (playlist) step { worker.importPlaylist(source, withVod = false) }
    if (guide) step { worker.importEpg(source) }
    if (vod && source.config.isXtream) step { worker.importVod(source) }
    return error
}
