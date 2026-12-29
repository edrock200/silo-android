package org.siloserver.silo.common.iptv

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.iptv.live.IptvCatchupMode
import org.siloserver.silo.common.iptv.store.IptvChannelOverride
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.sync.IptvHttp
import org.siloserver.silo.common.iptv.sync.IptvMetaKeys
import org.siloserver.silo.common.iptv.sync.IptvRefreshScheduler
import org.siloserver.silo.common.iptv.sync.IptvSyncException
import org.siloserver.silo.common.iptv.sync.IptvSyncWorker
import org.siloserver.silo.common.iptv.sync.runIptvRefreshSteps

/** Ports of Plezilo's sync tests against the fake provider: import, rematch, order, failures, guard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IptvSyncTest {
    private lateinit var server: FakeIptvProvider
    private lateinit var store: IptvStore
    private val http = IptvHttp()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @BeforeTest
    fun setUp() {
        server = FakeIptvProvider().start()
        store = memoryIptvStore()
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        server.close()
        store.close()
    }

    private fun worker() = IptvSyncWorker(store, http, nowMs = { server.nowMs })

    private fun guideState(id: String) =
        Json.decodeFromString(IptvGuideState.serializer(), store.meta(id, IptvMetaKeys.GUIDE_STATE)!!)

    @Test
    fun m3uImportsChannelsHeadersHeaderGuideAndMatchesByTvgId(): Unit = runBlocking {
        val source = m3uSource(server.base)
        val w = worker()
        assertEquals(6, w.importPlaylist(source))
        val channels = store.channels(source.id)
        assertEquals("Channel 1 HD", channels.first().name)
        assertEquals("News", channels.first().group)
        assertEquals("FakePlayer/1.0", store.channel(source.id, channels.first().id)!!.headers["User-Agent"])
        assertEquals(IptvCatchupMode.SHIFT, channels.first().catchupMode, "the header catch-up applies to every entry")
        assertEquals(3, channels.first().catchupDays)
        assertEquals(listOf("${server.base}/epg.xml.gz"), w.guideUrls(source))

        assertEquals(6 * 24, w.importEpg(source))
        assertTrue(store.channels(source.id).all { it.epgChannelId == it.tvgId })
        val record = store.syncRecord(source.id, IptvSyncWorker.EPG_KIND)
        assertNotNull(record.lastSuccessMs)
        assertEquals(144, record.count)
        assertEquals("ok", guideState(source.id).own)
    }

    @Test
    fun keepsOnlyTheGuideWindow(): Unit = runBlocking {
        val source = m3uSource(server.base).let { it.copy(config = it.config.copy(epgPastDays = 0, epgFutureDays = 1)) }
        val w = IptvSyncWorker(store, http, nowMs = { server.nowMs + (34 * 3600 * 1000L) })
        w.importPlaylist(source)
        assertEquals(0, w.importEpg(source), "every programme ended before the window")
    }

    @Test
    fun refreshKeepsFavouritesAndUserChanges(): Unit = runBlocking {
        val source = m3uSource(server.base)
        val w = worker()
        w.importPlaylist(source)
        val first = store.channels(source.id).first()
        store.setFavoriteChannelIds(source.id, listOf(first.id))
        store.setChannelOverride(source.id, first.id, IptvChannelOverride(name = "Renamed", number = "7"))
        w.importPlaylist(source)
        val again = store.channels(source.id).first()
        assertEquals(first.id, again.id)
        assertEquals("Renamed", again.name)
        assertEquals("7", again.number)
        assertEquals(listOf(first.id), store.favoriteChannelIds(source.id))
    }

    @Test
    fun failingGuideKeepsThePreviousGuide(): Unit = runBlocking {
        val source = m3uSource(server.base)
        val w = worker()
        w.importPlaylist(source)
        w.importEpg(source)
        server.failEverything = true
        assertFailsWith<IptvSyncException> { w.importEpg(source) }
        assertEquals(144, store.programmeCount(source.id))
        assertEquals("HTTP 500", store.syncRecord(source.id, IptvSyncWorker.EPG_KIND).error)
        // A failing playlist keeps the channels too.
        assertFailsWith<IptvSyncException> { w.importPlaylist(source) }
        assertEquals(6, store.channelCount(source.id))
    }

    @Test
    fun matchesByNormalisedNameAndHonoursManualMapping(): Unit = runBlocking {
        val source = m3uSource(server.base)
        val w = worker()
        w.importPlaylist(source)
        w.importEpg(source)
        store.replaceChannels(
            source.id,
            listOf(
                IptvChannel(sourceId = source.id, id = "lone", name = "UK: CHANNEL 2 (1080p)", sortIndex = 0, url = "http://x.example/1"),
                IptvChannel(sourceId = source.id, id = "manual", name = "Something", sortIndex = 1, url = "http://x.example/2"),
            ),
            emptyList(),
        )
        store.setChannelOverride(source.id, "manual", IptvChannelOverride(epgId = "ch5.fake"))
        w.rematch(source)
        assertEquals("ch2.fake", store.channel(source.id, "lone")!!.epgChannelId)
        assertEquals("ch5.fake", store.channel(source.id, "manual")!!.epgChannelId)
    }

    @Test
    fun m3uMovieFilesOptIn(): Unit = runBlocking {
        server.extraM3u = "#EXTINF:-1 tvg-logo=\"${server.base}/p/a.jpg\" group-title=\"Films\",Arrival Day (2016)\n" +
            "#EXTVLCOPT:http-referrer=https://ref.example/\n${server.base}/files/arrival.mkv\n" +
            "#EXTINF:-1 group-title=\"VOD\",Night Train\n${server.base}/files/night\n" +
            "#EXTINF:-1 group-title=\"VOD\",Live in VOD group\n${server.base}/live/x/y/9.ts\n"
        val off = m3uSource(server.base)
        assertEquals(9, worker().importPlaylist(off))
        val on = off.copy(config = off.config.copy(m3uMoviesAsVod = true))
        assertEquals(7, worker().importPlaylist(on), "the .ts entry in a VOD group stays a channel")
        val (rows, total) = store.vodPage(on.id, IptvGroupKind.MOVIE, 0, 10)
        assertEquals(2, total)
        val arrival = rows.first { it.name.startsWith("Arrival") }
        assertEquals(2016, arrival.year)
        assertEquals("https://ref.example/", store.vodRow(arrival.sourceId, IptvGroupKind.MOVIE, arrival.id)!!.headers["Referer"])
        assertEquals(9, worker().importPlaylist(off))
        assertEquals(0, store.vodCount(off.id, IptvGroupKind.MOVIE), "turning it off clears the movies")
    }

    @Test
    fun xtreamRefusedLoginIsAnAuthFailure(): Unit = runBlocking {
        server.refuseLogin = true
        val e = assertFailsWith<IptvSyncException> { worker().importPlaylist(xtreamSource(server.base)) }
        assertTrue(e.authFailed)
        assertEquals("login refused", store.syncRecord("iptv-test-xc", IptvSyncWorker.PLAYLIST_KIND).error)
    }

    @Test
    fun xtreamRefreshOrderGuideBeforeVod(): Unit = runBlocking {
        val source = xtreamSource(server.base)
        // Order is observed from the request log: channels, then the guide (xmltv.php), then movies.
        val error = runIptvRefreshSteps(worker(), source, playlist = true, guide = true, vod = true)
        assertNull(error)
        val paths = server.requests.map { it.encodedPath + "?" + (it.queryParameter("action") ?: "") }
        val xmltv = paths.indexOfFirst { it.startsWith("/xmltv.php") }
        val vod = paths.indexOfFirst { it.endsWith("get_vod_streams") }
        val live = paths.indexOfFirst { it.endsWith("get_live_streams") }
        assertTrue(live in 0 until xmltv && xmltv < vod, "channels, then guide, then VOD: $paths")
        assertEquals(6 * 24, store.programmeCount(source.id))
        assertEquals(6, store.channelCount(source.id))
        assertEquals(4, store.vodCount(source.id, IptvGroupKind.MOVIE))
        assertEquals(1, store.vodCount(source.id, IptvGroupKind.SERIES))
        assertEquals("ok", guideState(source.id).own)
        val first = store.channel(source.id, "x1001")!!
        assertEquals(IptvCatchupMode.XTREAM, first.catchupMode)
        assertEquals(5, first.catchupDays)
        assertEquals("ch1.fake", first.epgChannelId)
        assertEquals("1001", first.xtreamId)
        assertEquals("", first.url, "no Xtream address is stored")
        assertNotNull(store.meta(source.id, IptvMetaKeys.ACCOUNT))
        assertNotNull(store.syncRecord(source.id, IptvSyncWorker.VOD_KIND).lastSuccessMs)
    }

    @Test
    fun gzipGuideWithoutGzipContentType(): Unit = runBlocking {
        server.xmltvGzipNoHeader = true
        val source = xtreamSource(server.base)
        assertNull(runIptvRefreshSteps(worker(), source, playlist = true, guide = true, vod = true))
        assertEquals(144, store.programmeCount(source.id))
    }

    @Test
    fun xtreamFailedGuideDoesNotStopVod(): Unit = runBlocking {
        server.xmltvStatus = 404
        val source = xtreamSource(server.base)
        val error = runIptvRefreshSteps(worker(), source, playlist = true, guide = true, vod = true)
        assertEquals("HTTP 404", error)
        assertEquals("failed", guideState(source.id).own)
        assertEquals(0, store.programmeCount(source.id))
        assertEquals(4, store.vodCount(source.id, IptvGroupKind.MOVIE))
    }

    @Test
    fun emptyXtreamChannelListNeverWipesTheChannels(): Unit = runBlocking {
        val source = xtreamSource(server.base)
        worker().importPlaylist(source)
        val channels = store.channelCount(source.id)
        assertTrue(channels > 0)
        for (body in listOf("[]", "null", "")) {
            server.rawAnswers["get_live_streams"] = body
            val e = assertFailsWith<IptvSyncException>("body '$body'") { worker().importPlaylist(source) }
            assertEquals("the playlist has no channels", e.message)
            assertEquals(channels, store.channelCount(source.id), "body '$body' kept the channels")
            assertEquals("the playlist has no channels", store.syncRecord(source.id, IptvSyncWorker.PLAYLIST_KIND).error)
        }
    }

    @Test
    fun emptyXtreamVodListKeepsStoredRowsAndRecordsAnError(): Unit = runBlocking {
        val source = xtreamSource(server.base)
        worker().importPlaylist(source)
        assertEquals(4, store.vodCount(source.id, IptvGroupKind.MOVIE))
        for (body in listOf("[]", "null", "")) {
            server.rawAnswers["get_vod_streams"] = body
            val error = runIptvRefreshSteps(worker(), source, playlist = false, guide = false, vod = true)
            assertNotNull(error, "body '$body'")
            assertEquals(4, store.vodCount(source.id, IptvGroupKind.MOVIE), "body '$body' kept the movies")
            assertEquals(1, store.vodCount(source.id, IptvGroupKind.SERIES), "series still imported")
            assertNotNull(store.syncRecord(source.id, IptvSyncWorker.VOD_KIND).error)
        }
        // The full refresh path (channels with VOD) keeps them too and still succeeds for channels.
        assertEquals(6, worker().importPlaylist(source))
        assertEquals(4, store.vodCount(source.id, IptvGroupKind.MOVIE))
        assertNotNull(store.syncRecord(source.id, IptvSyncWorker.VOD_KIND).error)
    }

    @Test
    fun emptyXtreamVodListOnAFirstReadIsFine(): Unit = runBlocking {
        val source = xtreamSource(server.base)
        server.rawAnswers["get_series"] = "[]"
        assertNull(runIptvRefreshSteps(worker(), source, playlist = true, guide = false, vod = true))
        assertEquals(0, store.vodCount(source.id, IptvGroupKind.SERIES))
        assertEquals(4, store.vodCount(source.id, IptvGroupKind.MOVIE))
        assertNull(store.syncRecord(source.id, IptvSyncWorker.VOD_KIND).error)
    }

    @Test
    fun cutOffListKeepsStoredChannelsAndMovies(): Unit = runBlocking {
        val source = xtreamSource(server.base)
        worker().importPlaylist(source)
        val channels = store.channelCount(source.id)
        val movies = store.vodCount(source.id, IptvGroupKind.MOVIE)
        assertTrue(channels > 0 && movies > 0)
        server.truncateLists = true
        assertFailsWith<IptvSyncException> { worker().importPlaylist(source) }
        assertEquals(channels, store.channelCount(source.id), "the swap never happened")
        assertEquals(movies, store.vodCount(source.id, IptvGroupKind.MOVIE))
    }

    @Test
    fun schedulerSharesARunningRefreshAndRunsTheCrashLoopGuard(): Unit = runBlocking {
        val source = m3uSource(server.base)
        var now = server.nowMs
        val scheduler = IptvRefreshScheduler(store, http, scope, nowMs = { now }, startDelayMs = 0, startDeadlineMs = 0)
        val a = scheduler.refreshAsync(source, IptvRefreshKind.ALL)
        val b = scheduler.refreshAsync(source, IptvRefreshKind.ALL)
        assertTrue(a === b, "one in flight per source")
        assertNull(a.await())
        assertEquals(IptvSyncPhase.DONE, scheduler.status(source.id).value.phase)
        assertNotNull(scheduler.status(source.id).value.playlist.lastSuccessMs)

        // Fresh: a check reads nothing.
        val before = server.requests.size
        scheduler.check(source)
        assertEquals(before, server.requests.size)

        // The app died mid-refresh twice in a row: held until the next interval.
        store.putMeta(source.id, IptvRefreshScheduler.RUNNING_SINCE_KEY, "1")
        store.putMeta(source.id, IptvRefreshScheduler.INTERRUPTED_KEY, "1")
        now += 25 * 3_600_000L // stale
        val guarded = IptvRefreshScheduler(store, http, scope, nowMs = { now }, startDelayMs = 0, startDeadlineMs = 0)
        guarded.check(source)
        assertEquals(before, server.requests.size, "the automatic refresh waits")
        assertEquals("interrupted", store.syncRecord(source.id, IptvSyncWorker.PLAYLIST_KIND).error)
        assertNotNull(store.meta(source.id, IptvRefreshScheduler.HOLD_UNTIL_KEY))
        // An asked refresh is never blocked and clears the guard.
        assertNull(guarded.refresh(source, IptvRefreshKind.PLAYLIST))
        assertNull(store.meta(source.id, IptvRefreshScheduler.HOLD_UNTIL_KEY))
        assertNull(store.meta(source.id, IptvRefreshScheduler.INTERRUPTED_KEY))
        assertNull(store.meta(source.id, IptvRefreshScheduler.RUNNING_SINCE_KEY))
    }

    @Test
    fun aRefreshAskedForWithNewSettingsFollowsTheOneUnderWay(): Unit = runBlocking {
        val source = m3uSource(server.base)
        store.putSource(source)
        val scheduler = IptvRefreshScheduler(store, http, scope, nowMs = { server.nowMs }, startDelayMs = 3_600_000)
        val changed = source.copy(config = source.config.copy(epgFutureDays = source.config.epgFutureDays + 1))
        val first = scheduler.refreshAsync(source, IptvRefreshKind.GUIDE_AND_VOD)
        val second = scheduler.refreshAsync(changed, IptvRefreshKind.ALL)
        assertTrue(first !== second)
        assertTrue(second === scheduler.refreshAsync(changed, IptvRefreshKind.PLAYLIST), "one waits per source")
        first.await()
        assertNull(second.await())
        assertEquals(6, store.channelCount(source.id), "the playlist was read by the second")
        assertTrue(!scheduler.isRunning(source.id))
    }

    @Test
    fun aSourceRemovedDuringItsRefreshLeavesNothing(): Unit = runBlocking {
        val source = m3uSource(server.base)
        store.putSource(source)
        val scheduler = IptvRefreshScheduler(store, http, scope, nowMs = { server.nowMs }, startDelayMs = 3_600_000)
        val refresh = scheduler.refreshAsync(source, IptvRefreshKind.ALL)
        scheduler.forget(source.id)
        store.deleteSource(source.id)
        refresh.await()
        assertEquals(0, store.channelCount(source.id))
        assertEquals(0, store.programmeCount(source.id))
        assertNull(store.syncRecord(source.id, IptvSyncWorker.PLAYLIST_KIND).lastSuccessMs)
        assertTrue(!scheduler.isRunning(source.id))
    }
}
