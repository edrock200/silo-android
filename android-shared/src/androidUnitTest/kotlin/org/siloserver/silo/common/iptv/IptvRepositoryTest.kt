package org.siloserver.silo.common.iptv

import androidx.test.core.app.ApplicationProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.iptv.store.IptvChannelOverride
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.sync.IptvHttp
import org.siloserver.silo.common.iptv.sync.IptvRefreshScheduler

/** The repository (Plezilo's client) against the fake provider: live, parental, favourites, VOD, scopes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IptvRepositoryTest {
    private lateinit var server: FakeIptvProvider
    private lateinit var store: IptvStore
    private lateinit var repo: IptvRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scopeA = IptvScope("server-1", "account-1", "profile-a")
    private val scopeB = IptvScope("server-1", "account-1", "profile-b")
    private val active = MutableStateFlow<IptvScope?>(scopeA)
    private val backgroundRefresh = java.util.concurrent.CopyOnWriteArrayList<Boolean>()

    @BeforeTest
    fun setUp() {
        server = FakeIptvProvider().start()
        store = memoryIptvStore()
        val http = IptvHttp()
        // Automatic refreshes never start here (asked refreshes only).
        val scheduler = IptvRefreshScheduler(store, http, scope, nowMs = { server.nowMs }, startDelayMs = 3_600_000)
        repo = IptvRepository(
            context = ApplicationProvider.getApplicationContext(),
            store = store,
            scopeSource = object : IptvScopeSource {
                override val scope: StateFlow<IptvScope?> = active
            },
            scheduler = scheduler,
            http = http,
            appScope = scope,
            nowMs = { server.nowMs },
            backgroundRefresh = { _, on -> backgroundRefresh += on },
        )
        repo.start()
        awaitScope(scopeA)
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        server.close()
        store.close()
    }

    private fun awaitScope(s: IptvScope?) = runBlocking {
        withTimeout(5_000) { while (repo.scope.value != s) delay(10) }
        repo.reloadSources()
    }

    private fun m3uConfig() = IptvSourceConfig(type = IptvSourceType.M3U_URL, name = "Playlist", m3uUrl = "${server.base}/playlist.m3u")
    private fun xtreamConfig() = IptvSourceConfig(
        type = IptvSourceType.XTREAM, name = "Xtream", xtreamServer = server.base, xtreamUsername = "demo", xtreamPassword = "secret",
    )

    private suspend fun add(config: IptvSourceConfig): IptvSource {
        val source = (repo.addSource(config, refresh = false) as IptvResult.Ok).value
        // (A failing guide is reported but does not stop the channels.)
        repo.refreshAndWait(source.id, IptvRefreshKind.ALL)
        withTimeout(5_000) { while (!repo.hasLiveTv.value) delay(10) }
        return source
    }

    @Test
    fun sourcesArePerProfile(): Unit = runBlocking {
        val source = add(m3uConfig())
        assertEquals(listOf(source.id), repo.sources.value.map { it.id })
        assertEquals("Playlist", store.source(source.id)!!.config.name)
        active.value = scopeB
        awaitScope(scopeB)
        assertTrue(repo.sources.value.isEmpty(), "another profile sees nothing")
        assertTrue(repo.shownChannels().isEmpty())
        assertFalse(repo.hasLiveTv.value)
        active.value = scopeA
        awaitScope(scopeA)
        assertEquals(6, repo.shownChannels().size)
    }

    @Test
    fun backgroundRefreshRunsOnlyWhileTheDeviceHasASource(): Unit = runBlocking {
        val a = (repo.addSource(m3uConfig(), refresh = false) as IptvResult.Ok).value
        assertEquals(listOf(true), backgroundRefresh.toList())
        active.value = scopeB
        awaitScope(scopeB)
        val b = (repo.addSource(m3uConfig(), refresh = false) as IptvResult.Ok).value
        active.value = scopeA
        awaitScope(scopeA)
        repo.removeSource(a.id)
        assertEquals(listOf(true, true), backgroundRefresh.toList(), "profile B still has a source")
        active.value = scopeB
        awaitScope(scopeB)
        repo.removeSource(b.id)
        assertEquals(listOf(true, true, false), backgroundRefresh.toList(), "the last source went: cancelled")
    }

    @Test
    fun lockedGroupChannelsAndTheirRecordingsStayLockedWhenOpenedDirectly(): Unit = runBlocking {
        val source = add(m3uConfig())
        val sport = repo.shownChannels().first { it.channel.group == "Sport" }.channel
        val news = repo.shownChannels().first { it.channel.group == "News" }.channel
        val programme = IptvProgramme("x", server.nowMs / 1000 + 3600, server.nowMs / 1000 + 7200, "Match")
        repo.scheduleRecording(source.id, sport.id, programme, sport.name)
        repo.scheduleRecording(source.id, news.id, programme.copy(title = "Bulletin"), news.name)
        repo.setParentalPin("1234")
        repo.setGroupLocked(source.id, "Sport", true)
        assertTrue(repo.isChannelLocked(source.id, sport.id), "a direct open (reminder, search, recording) is refused")
        assertFalse(repo.isChannelLocked(source.id, news.id))
        assertEquals(listOf("Bulletin"), repo.recordings().map { it.title }, "recordings of locked channels are hidden")
        assertTrue(repo.unlockParental("1234"))
        assertFalse(repo.isChannelLocked(source.id, sport.id))
        assertEquals(setOf("Match", "Bulletin"), repo.recordings().map { it.title }.toSet())
        repo.lockParental()
        assertTrue(repo.isChannelLocked(source.id, sport.id))
    }

    @Test
    fun numberingGroupsHidingAndParentalLock(): Unit = runBlocking {
        val source = add(m3uConfig())
        var shown = repo.shownChannels()
        assertEquals(listOf("101", "103", "105", "102", "104", "106"), shown.map { it.number }, "News first, then Sport")
        assertEquals(listOf("News", "Sport"), repo.groups().map { it.name })

        repo.setGroupHidden(source.id, IptvGroupKind.LIVE, "Sport", true)
        repo.setChannelOverride(source.id, shown.first().channel.id, IptvChannelOverride(hidden = true))
        assertEquals(listOf("103", "105"), repo.shownChannels().map { it.number })
        repo.setGroupHidden(source.id, IptvGroupKind.LIVE, "Sport", false)
        repo.setChannelOverride(source.id, shown.first().channel.id, IptvChannelOverride())

        repo.updateSource(source.id, repo.sources.value.single().config.copy(numbering = IptvChannelNumbering.AUTOMATIC))
        repo.setGroupLocked(source.id, "Sport", true)
        shown = repo.shownChannels()
        assertEquals(listOf("1", "2", "3"), shown.map { it.number })
        assertEquals(listOf("News"), repo.groups().map { it.name })
        assertFalse(repo.unlockParental("1234"), "no PIN: locked groups stay hidden")
        repo.setParentalPin("1234")
        assertTrue(repo.hasParentalPin())
        assertFalse(repo.unlockParental("0000"))
        assertTrue(repo.unlockParental("1234"))
        assertEquals(6, repo.shownChannels().size)
        // A profile switch locks again.
        active.value = scopeB
        awaitScope(scopeB)
        active.value = scopeA
        awaitScope(scopeA)
        assertFalse(repo.parentalUnlocked.value)
        assertEquals(3, repo.shownChannels().size)
    }

    @Test
    fun guideNowNextScheduleShiftAndSearch(): Unit = runBlocking {
        val source = add(m3uConfig())
        val first = repo.shownChannels().first()
        val nn = repo.nowNext(listOf(first.ref))[first.ref]!!
        assertTrue(nn.now!!.title.startsWith("Show 6 on"))
        assertTrue(nn.next!!.title.startsWith("Show 7 on"))

        val nowSec = server.nowMs / 1000
        val raw = repo.schedule(listOf(first.ref), nowSec, nowSec + 2 * 3600)[first.ref]!!
        repo.updateSource(source.id, repo.sources.value.single().config.copy(epgShiftMinutes = 60))
        val shifted = repo.schedule(listOf(first.ref), nowSec, nowSec + 2 * 3600)[first.ref]!!
        val slot = raw.first().startSec + 3600
        assertEquals(raw.first().title, shifted.first { it.startSec == slot }.title, "a 60-minute shift moves each programme an hour later")

        assertEquals("Channel 3 HD", repo.searchChannels("Channel 3").first().channel.name)
        val hits = repo.searchProgrammes("Show 9 on 2")
        assertEquals("Show 9 on 2", hits.first().programme.title)
        assertEquals("Channel 2 HD", hits.first().channel.channel.name)
    }

    @Test
    fun favouritesRecentsAndLiveStreamWithCatchup(): Unit = runBlocking {
        add(m3uConfig())
        val channels = repo.shownChannels()
        assertTrue(repo.toggleFavorite(channels[2].ref))
        assertTrue(repo.toggleFavorite(channels[0].ref))
        assertEquals(listOf(channels[2].ref, channels[0].ref), repo.favorites().map { it.ref })
        repo.reorderFavorites(listOf(channels[0].ref, channels[2].ref))
        assertEquals(listOf(channels[0].ref, channels[2].ref), repo.favorites().map { it.ref })
        assertFalse(repo.toggleFavorite(channels[2].ref))

        val ch = channels.first()
        val live = (repo.liveStream(ch.channel.sourceId, ch.channel.id) as IptvResult.Ok).value
        assertEquals("${server.base}/stream/1.ts", live.url)
        assertEquals("FakePlayer/1.0", live.headers["User-Agent"])
        assertTrue(live.isLive)
        assertEquals(3, live.catchup!!.days)
        val hourAgo = server.nowMs - 3_600_000
        val archive = (repo.liveStream(ch.channel.sourceId, ch.channel.id, atEpochMs = hourAgo) as IptvResult.Ok).value
        assertTrue(archive.url.startsWith("${server.base}/stream/1.ts?utc=${hourAgo / 1000}"))
        assertFalse(archive.isLive)
        val nearLive = (repo.liveStream(ch.channel.sourceId, ch.channel.id, atEpochMs = server.nowMs - 10_000) as IptvResult.Ok).value
        assertTrue(nearLive.isLive, "within 45 s of now plays live")
        assertEquals(listOf(ch.ref), repo.recents().map { it.ref })
    }

    @Test
    fun xtreamPerChannelGuideFallbackAndPlayback(): Unit = runBlocking {
        server.xmltvStatus = 404
        val source = add(xtreamConfig())
        val x1 = IptvChannelRef(source.id, "x1001")
        val nn = repo.nowNext(listOf(x1))[x1]!!
        assertEquals("Table 1001 at 0", nn.now?.title)
        assertEquals("Table 1001 at 1", nn.next?.title)
        assertEquals(1, server.actions("get_simple_data_table"))
        repo.nowNext(listOf(x1))
        assertEquals(1, server.actions("get_simple_data_table"), "fresh for 2 h: asked once")

        val before = repo.guideRevision.value
        repo.guideRowsShown(listOf(IptvChannelRef(source.id, "x1002"), IptvChannelRef(source.id, "x1003")))
        withTimeout(10_000) { while (repo.guideRevision.value == before) delay(20) }
        val nowSec = server.nowMs / 1000
        val grid = repo.schedule(null, nowSec, nowSec + 2 * 3600)
        assertTrue(grid[IptvChannelRef(source.id, "x1002")]!!.first().title.startsWith("Table 1002"))
        assertTrue(grid[IptvChannelRef(source.id, "x1003")]!!.first().title.startsWith("Table 1003"))

        val live = (repo.liveStream(source.id, "x1001") as IptvResult.Ok).value
        assertEquals("${server.base}/live/demo/secret/1001.ts", live.url)
        assertEquals(5, live.catchup!!.days)
        val start = server.nowMs - 2 * 3_600_000
        val archive = (repo.liveStream(source.id, "x1001", atEpochMs = start) as IptvResult.Ok).value
        assertTrue(archive.url.startsWith("${server.base}/timeshift/demo/secret/120/"), archive.url.substringBefore("/demo"))
        assertTrue(repo.liveStream(source.id, "x1002", atEpochMs = start) is IptvResult.Failed, "no archive on x1002")
    }

    @Test
    fun xtreamMoviesSeriesProgressAndContinueWatching(): Unit = runBlocking {
        val source = add(xtreamConfig())
        val categories = repo.vodCategories(source.id, IptvGroupKind.MOVIE)
        assertEquals(listOf("Action", "Drama"), categories.map { it.name })
        assertEquals(listOf(2, 2), categories.map { it.count })
        val page = repo.vodPage(source.id, IptvGroupKind.MOVIE, sort = IptvVodSort.RATING, descending = true)
        assertEquals(4, page.total)
        assertEquals("Movie 4 (2014)", page.rows.first().name)
        assertEquals(2014, page.rows.first().year)
        assertEquals(2, repo.vodPage(source.id, IptvGroupKind.MOVIE, categoryId = "10").total)

        val movie = (repo.movie(source.id, "m2001") as IptvResult.Ok).value
        assertEquals("Movie 1", movie.title)
        assertEquals(5_400_000L, movie.durationMs)
        assertEquals(listOf("Actor One", "Actor Two"), movie.cast)
        assertEquals("mkv", movie.extension)
        repo.movie(source.id, "m2001")
        assertEquals(1, server.actions("get_vod_info"), "details are cached")
        val stream = (repo.vodStream(source.id, "m2001") as IptvResult.Ok).value
        assertEquals("${server.base}/movie/demo/secret/2001.mkv", stream.url)

        val series = (repo.series(source.id, "s3001") as IptvResult.Ok).value
        assertEquals(listOf(1, 2), series.seasons.map { it.number })
        assertEquals(3, series.episodeCount)
        val episodes = (repo.episodes(source.id, "s3001") as IptvResult.Ok).value
        assertEquals(listOf("Pilot", "Second", "Return"), episodes.map { it.title })
        assertEquals(listOf("Return"), (repo.episodes(source.id, "s3001.2") as IptvResult.Ok).value.map { it.title })
        val episodeStream = (repo.vodStream(source.id, episodes[2].itemId) as IptvResult.Ok).value
        assertEquals("${server.base}/series/demo/secret/4003.mkv", episodeStream.url)

        repo.saveProgress(source.id, "m2001", 600_000, 5_400_000, mapOf("title" to "Movie 1"))
        repo.saveProgress(source.id, episodes[0].itemId, 1_400_000, 1_500_000)
        assertEquals(listOf("m2001"), repo.continueWatching().map { it.itemId })
        assertTrue(repo.progress(source.id, episodes[0].itemId)!!.watched, "past 90 % counts as watched")
        assertEquals(1, (repo.series(source.id, "s3001") as IptvResult.Ok).value.watchedCount)
        repo.setWatched(source.id, "m2001", true)
        assertTrue(repo.continueWatching().isEmpty())
    }

    @Test
    fun remindersRecordingsRulesAndRemoval(): Unit = runBlocking {
        val source = add(m3uConfig())
        val ch = repo.shownChannels().first()
        val nowSec = server.nowMs / 1000
        val programme = repo.schedule(listOf(ch.ref), nowSec + 3600, nowSec + 7200)[ch.ref]!!.first()
        assertTrue(repo.toggleReminder(source.id, ch.channel.id, programme, ch.channel.name))
        assertEquals(1, repo.reminders().size)
        assertFalse(repo.toggleReminder(source.id, ch.channel.id, programme))

        val rule = repo.newRule(source.id, programme.title, ch.channel.id, ch.channel.name, keepLast = 2)
        repo.saveRule(rule)
        val rec = repo.scheduleRecording(source.id, ch.channel.id, programme, ch.channel.name, ruleId = rule.id)
        assertEquals(rec.id, repo.scheduleRecording(source.id, ch.channel.id, programme).id, "booked once")
        assertEquals(1, repo.recordings().size)
        assertNotNull(repo.recordingTarget(source.id, ch.channel.id))
        repo.deleteRule(rule.id)
        assertEquals(IptvRecordingState.CANCELLED, repo.recording(rec.id)!!.state)
        assertTrue(repo.rules().isEmpty())

        repo.removeSource(source.id)
        assertTrue(repo.sources.value.isEmpty())
        assertTrue(repo.recordings().isEmpty())
        assertEquals(0, store.channelCount(source.id))
        assertFalse(repo.hasLiveTv.value)
    }

    @Test
    fun testXtreamLoginAndValidation(): Unit = runBlocking {
        assertTrue(repo.testXtreamLogin(server.base, "demo", "secret") is IptvResult.Ok)
        assertEquals(IptvResult.Failed(IptvError.LoginRefused), repo.testXtreamLogin(server.base, "demo", "wrong"))
        assertTrue(repo.addSource(m3uConfig().copy(m3uUrl = " "), refresh = false) is IptvResult.Failed)
    }

    @Test
    fun takingALockOffAGroupNeedsThePin(): Unit = runBlocking {
        val source = add(m3uConfig())
        assertTrue(repo.liveTvResolved.value)
        fun locked() = repo.sources.value.single().config.lockedGroups
        assertTrue(repo.setGroupLocked(source.id, "Sport", true))
        assertTrue(repo.setGroupLocked(source.id, "Sport", false), "no PIN is set")
        repo.setParentalPin("1234")
        assertTrue(repo.setGroupLocked(source.id, "Sport", true), "locking never needs it")
        assertFalse(repo.setGroupLocked(source.id, "Sport", false))
        assertFalse(repo.unlockGroupWithPin(source.id, "Sport", "0000"))
        assertEquals(listOf("Sport"), locked())
        assertTrue(repo.unlockGroupWithPin(source.id, "Sport", "1234"))
        assertEquals(emptyList(), locked())
        assertFalse(repo.parentalUnlocked.value, "other locked groups stay hidden")
    }

    @Test
    fun aStoredPinIsOnlyReplacedOrRemovedWithIt(): Unit = runBlocking {
        assertTrue(repo.setParentalPin("1234"))
        assertFalse(repo.setParentalPin("9999"), "a screen that hasn't noticed the PIN yet")
        assertFalse(repo.setParentalPin("9999", current = "0000"))
        assertFalse(repo.setParentalPin(null))
        assertTrue(repo.isParentalPin("1234"))
        assertFalse(repo.parentalUnlocked.value, "checking shows nothing")
        assertTrue(repo.setParentalPin("5678", current = "1234"))
        assertTrue(repo.setParentalPin(null, current = "5678"))
        assertFalse(repo.hasParentalPin())
    }

    @Test
    fun anEpisodeWithTheProviderDownFailsInsteadOfThrowing(): Unit = runBlocking {
        val source = add(xtreamConfig())
        val episode = (repo.episodes(source.id, "s3001") as IptvResult.Ok).value.first().itemId
        repo.refreshAndWait(source.id) // forgets the details, a moment after it returns
        server.failEverything = true
        withTimeout(5_000) { while (repo.vodStream(source.id, episode) !is IptvResult.Failed) delay(10) }
    }

    @Test
    fun aFavouriteKeepsTheChannelListAndAChangeToItDoesNot(): Unit = runBlocking {
        val source = add(m3uConfig())
        // The end of the refresh reaches the repository a moment after it returns, and rebuilds the list.
        var before = repo.shownChannels()
        withTimeout(5_000) { while (true) { delay(100); val now = repo.shownChannels(); if (now === before) break; before = now } }
        repo.toggleFavorite(before.first().ref)
        assertTrue(repo.shownChannels() === before)
        repo.setGroupHidden(source.id, IptvGroupKind.LIVE, "Sport", true)
        assertEquals(3, repo.shownChannels().size)
    }
}
