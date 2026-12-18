package org.siloserver.silo.common.iptv

import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.iptv.record.IptvHlsPlaylist
import org.siloserver.silo.common.iptv.record.IptvRecorder
import org.siloserver.silo.common.iptv.record.IptvRecorderState
import org.siloserver.silo.common.iptv.record.IptvSeriesRules
import org.siloserver.silo.common.iptv.store.IptvChannelOverride
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.sync.IptvHttp
import org.siloserver.silo.common.iptv.sync.IptvRefreshScheduler

/** Recorder, series rules and keep-last (port of Plezilo's `iptv_recording_test.dart`). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IptvRecordingTest {
    private lateinit var server: FakeIptvProvider
    private lateinit var store: IptvStore
    private lateinit var repo: IptvRepository
    private lateinit var recorder: IptvRecorder
    private lateinit var rules: IptvSeriesRules
    private lateinit var dir: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val profile = IptvScope("server-1", "account-1", "profile-a")
    private val active = MutableStateFlow<IptvScope?>(profile)

    @BeforeTest
    fun setUp() {
        server = FakeIptvProvider().start()
        // Real time: the recorder waits on the wall clock.
        server.nowMs = System.currentTimeMillis()
        store = memoryIptvStore()
        val http = IptvHttp()
        val scheduler = IptvRefreshScheduler(store, http, scope, nowMs = { server.nowMs }, startDelayMs = 3_600_000)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        dir = File(context.cacheDir, "rec-${System.nanoTime()}")
        repo = IptvRepository(
            context = context,
            store = store,
            scopeSource = object : IptvScopeSource {
                override val scope: StateFlow<IptvScope?> = active
            },
            scheduler = scheduler,
            http = http,
            appScope = scope,
            nowMs = { server.nowMs },
            recordingsDir = dir,
        )
        repo.start()
        runBlocking {
            withTimeout(5_000) { while (repo.scope.value != profile) delay(10) }
            repo.reloadSources()
        }
        recorder = IptvRecorder(context, store, repo, http, scope, retryUnitMs = 50)
        rules = IptvSeriesRules(store, repo, recorder, nowMs = { server.nowMs })
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        server.close()
        store.close()
        dir.deleteRecursively()
    }

    private suspend fun addSource(): IptvSource {
        val config = IptvSourceConfig(type = IptvSourceType.M3U_URL, name = "Playlist", m3uUrl = "${server.base}/playlist.m3u")
        val source = (repo.addSource(config, refresh = false) as IptvResult.Ok).value
        repo.refreshAndWait(source.id, IptvRefreshKind.ALL)
        return source
    }

    private fun channelNamed(sourceId: String, name: String) = store.channels(sourceId).first { it.name == name }

    private fun row(source: IptvSource, channelId: String, start: Long, stop: Long, state: IptvRecordingState = IptvRecordingState.SCHEDULED, id: String = "r$start") =
        IptvRecording(id, source.id, channelId, "Channel", "A test recording", start, stop, state)

    private suspend fun awaitState(id: String, state: IptvRecordingState, timeoutMs: Long = 8_000): IptvRecording =
        withTimeout(timeoutMs) {
            var r = store.recording(id)
            while (r?.state != state) {
                delay(50)
                r = store.recording(id)
            }
            r
        }

    @Test
    fun recordsAStreamToAFileUntilTheStopTimeThenPlaysAndDeletesIt(): Unit = runBlocking {
        val source = addSource()
        val ch = channelNamed(source.id, "Channel 1 HD")
        val now = server.nowMs / 1000
        repo.putRecording(row(source, ch.id, now, now + 4, id = "rec1"))
        recorder.sync()
        assertTrue(recorder.isRecording("rec1"))
        assertTrue(recorder.state.value.isRecordingChannel(source.id, ch.id))
        val done = awaitState("rec1", IptvRecordingState.COMPLETED)
        assertTrue(done.bytes > 0)
        assertTrue(File(done.path!!).isFile)
        assertEquals(File(dir, "rec1.ts").path, done.path)
        assertTrue(server.requests.any { it.encodedPath == "/stream/1.ts" })
        // Reconnects: the fake stream ends after a few packets, the recorder keeps going until the stop.
        assertTrue(server.requests.count { it.encodedPath == "/stream/1.ts" } > 1)
        assertTrue(recorder.state.value.active.isEmpty())
        assertTrue(repo.recordingStream("rec1")!!.url.startsWith("file:"))

        recorder.delete("rec1")
        assertNull(store.recording("rec1"))
        assertFalse(File(done.path!!).exists())
    }

    @Test
    fun stoppingARunningRecordingKeepsWhatWasRecorded(): Unit = runBlocking {
        val source = addSource()
        val ch = channelNamed(source.id, "Channel 2 HD")
        val now = System.currentTimeMillis() / 1000
        repo.putRecording(row(source, ch.id, now, now + 600, id = "long"))
        recorder.sync()
        withTimeout(5_000) { while ((store.recording("long")?.state) != IptvRecordingState.RECORDING) delay(20) }
        delay(500)
        recorder.stop("long")
        val done = awaitState("long", IptvRecordingState.COMPLETED)
        assertTrue(done.bytes > 0)
    }

    @Test
    fun aCancelledScheduledRecordingIsNotStartedAndAnEndedProgrammeIsMissed(): Unit = runBlocking {
        val source = addSource()
        val ch = channelNamed(source.id, "Channel 1 HD")
        val now = server.nowMs / 1000
        repo.putRecording(row(source, ch.id, now + 3600, now + 7200, id = "later"))
        recorder.sync()
        assertEquals("later", recorder.state.value.next?.id)
        // An hour ahead: outside the 20-minute window (an alarm wakes the app for it), inside the fallback one.
        assertFalse(recorder.state.value.isArmed(server.nowMs))
        assertTrue(recorder.state.value.isArmed(server.nowMs, IptvRecorderState.armWindowMs(alarmCanWake = false, sdk = 34)))
        assertTrue(recorder.state.value.isArmed(server.nowMs, IptvRecorderState.armWindowMs(alarmCanWake = false, sdk = 35)))
        assertFalse(recorder.state.value.isArmed(server.nowMs, windowMs = 60_000))
        assertEquals((now + 3600) * 1000 - IptvRecorderState.ALARM_LEAD_MS, recorder.state.value.wakeAlarmAtMs(server.nowMs))
        assertNull(recorder.state.value.wakeAlarmAtMs((now + 3600) * 1000 - 15 * 60_000), "inside the window the service covers it")
        recorder.stop("later")
        assertEquals(IptvRecordingState.CANCELLED, store.recording("later")!!.state)
        recorder.sync()
        assertNull(recorder.state.value.next)
    }

    @Test
    fun restoreMarksACutOffRecordingInterruptedAndAMissedOneMissed(): Unit = runBlocking {
        val source = addSource()
        val now = server.nowMs / 1000
        store.putRecording(row(source, "c", now - 60, now + 600, IptvRecordingState.RECORDING, id = "a"))
        store.putRecording(row(source, "c", now - 600, now - 10, IptvRecordingState.SCHEDULED, id = "b"))
        recorder.restore()
        assertEquals(IptvRecordingState.FAILED, store.recording("a")!!.state)
        assertEquals(IptvRecorder.ERROR_INTERRUPTED, store.recording("a")!!.error)
        assertEquals(IptvRecordingState.FAILED, store.recording("b")!!.state)
        assertEquals(IptvRecorder.ERROR_MISSED, store.recording("b")!!.error)
    }

    @Test
    fun aRecordingOfAChannelThatIsGoneFails(): Unit = runBlocking {
        val source = addSource()
        val now = server.nowMs / 1000
        repo.putRecording(row(source, "no-such-channel", now, now + 60, id = "gone"))
        recorder.sync()
        val failed = awaitState("gone", IptvRecordingState.FAILED)
        assertEquals(IptvRecorder.ERROR_UNAVAILABLE, failed.error)
    }

    @Test
    fun removingASourceStopsItsRunningRecordingFirst(): Unit = runBlocking {
        val source = addSource()
        recorder.start()
        val ch = channelNamed(source.id, "Channel 1 HD")
        val now = System.currentTimeMillis() / 1000
        repo.putRecording(row(source, ch.id, now, now + 600, id = "running"))
        withTimeout(5_000) { while (!recorder.isRecording("running")) delay(20) }
        repo.removeSource(source.id)
        assertFalse(recorder.isRecording("running"))
        assertNull(store.recording("running"))
        assertFalse(File(dir, "running.ts").exists())
    }

    @Test
    fun recordsHlsByFollowingTheBestVariantAndAppendingSegments(): Unit = runBlocking {
        val hls = MockWebServer()
        val segmentBytes = ByteArray(1000) { 0x47 }
        hls.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.encodedPath) {
                "/live/master.m3u8" -> MockResponse().setBody(
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=3000000\nhigh.m3u8\n",
                )
                "/live/high.m3u8" -> MockResponse().setBody(
                    "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\nseg1.ts\n#EXTINF:2,\nseg2.ts\n#EXT-X-ENDLIST\n",
                )
                "/live/seg1.ts", "/live/seg2.ts" -> MockResponse().setBody(Buffer().write(segmentBytes))
                else -> MockResponse().setResponseCode(404)
            }
        }
        hls.start()
        try {
            server.extraM3u = "#EXTINF:-1 tvg-id=\"hls.fake\" group-title=\"News\",HLS channel\n${hls.url("/live/master.m3u8")}\n"
            val source = addSource()
            val ch = channelNamed(source.id, "HLS channel")
            val now = System.currentTimeMillis() / 1000
            repo.putRecording(row(source, ch.id, now, now + 30, id = "hls"))
            recorder.sync()
            val done = awaitState("hls", IptvRecordingState.COMPLETED)
            assertEquals(2000L, done.bytes)
            assertEquals(2000L, File(done.path!!).length())
            val paths = (1..hls.requestCount).map { hls.takeRequest().requestUrl!!.encodedPath }
            assertFalse("/live/low.m3u8" in paths)
            // A segment is appended once.
            assertEquals(1, paths.count { it == "/live/seg1.ts" })
        } finally {
            hls.shutdown()
        }
    }

    @Test
    fun hlsPlaylistsTheBestVariantThenSegments() {
        val master = IptvHlsPlaylist.parse(
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=3000000\nhigh.m3u8\n",
            "http://h.example/live/ch/index.m3u8",
        )
        assertEquals("http://h.example/live/ch/high.m3u8", master.variant)
        assertTrue(master.segments.isEmpty())
        val media = IptvHlsPlaylist.parse(
            "#EXTM3U\r\n#EXT-X-TARGETDURATION:4\r\n#EXTINF:4,\r\nseg1.ts\r\n#EXTINF:4,\r\nhttp://cdn.example/seg2.ts\r\n",
            "http://h.example/live/ch/high.m3u8",
        )
        assertEquals(listOf("http://h.example/live/ch/seg1.ts", "http://cdn.example/seg2.ts"), media.segments)
        assertEquals(4, media.targetDurationSec)
        assertFalse(media.ended)
    }

    // ---- series rules ---------------------------------------------------------

    /**
     * "Nightly" airs on channel 5 at +2 h (episode 1, new), +3 h (episode 1
     * again: a repeat), +4 h (episode 2), and on channel 6 at +5 h (episode 3,
     * new) and +6 h (episode 2 again).
     */
    private suspend fun seriesSource(): IptvSource {
        val base = (server.nowMs / 1000) / 3600 * 3600
        fun at(h: Int) = FakeIptvProvider.xmltvTime(base + h * 3600L)
        fun show(ch: Int, h: Int, ep: Int, isNew: Boolean = false) =
            "<programme start=\"${at(h)}\" stop=\"${at(h + 1)}\" channel=\"ch$ch.fake\"><title>Nightly</title>" +
                "<sub-title>Part $ep</sub-title><episode-num system=\"xmltv_ns\">0.$ep.</episode-num>" +
                "${if (isNew) "<new/>" else ""}</programme>\n"
        server.extraGuide = listOf(show(5, 2, 1, isNew = true), show(5, 3, 1), show(5, 4, 2), show(6, 5, 3, isNew = true), show(6, 6, 2))
            .joinToString("")
        return addSource()
    }

    private fun pending(): List<IptvRecording> =
        store.allRecordings().filter { it.state == IptvRecordingState.SCHEDULED }.sortedBy { it.startSec }

    @Test
    fun oneChannelEachEpisodeOnceARepeatSkipped(): Unit = runBlocking {
        val source = seriesSource()
        val ch5 = channelNamed(source.id, "Channel 5 HD")
        val rule = repo.newRule(source.id, "Nightly", ch5.id, ch5.name)
        assertEquals(2, rules.create(rule))
        val rows = pending()
        assertEquals(listOf("Nightly: Part 1", "Nightly: Part 2"), rows.map { it.title })
        assertEquals(listOf("ep:s01e02", "ep:s01e03"), rows.map { it.episode })
        assertTrue(rows.all { it.ruleId == rule.id && it.channelId == ch5.id })
        // Expanding again (a guide refresh) books nothing new.
        assertEquals(0, rules.expand())
        assertEquals(0, rules.expand(source.id))
    }

    @Test
    fun anyChannelAndNewOnlyAndDelete(): Unit = runBlocking {
        val source = seriesSource()
        val ch5 = channelNamed(source.id, "Channel 5 HD")
        val rule = repo.newRule(source.id, "Nightly", ch5.id, ch5.name, anyChannel = true)
        rules.create(rule)
        assertEquals(listOf("ep:s01e02", "ep:s01e03", "ep:s01e04"), pending().map { it.episode })

        rules.update(rule.copy(newOnly = true))
        val rows = pending()
        assertEquals(listOf("ep:s01e02", "ep:s01e04"), rows.map { it.episode })
        assertEquals(2, rows.map { it.channelId }.toSet().size)

        rules.delete(rule.id)
        assertTrue(repo.rules().isEmpty())
        assertTrue(pending().isEmpty())
    }

    @Test
    fun aCancelledAiringIsNotBookedAgainAndAHiddenChannelIsSkipped(): Unit = runBlocking {
        val source = seriesSource()
        val ch5 = channelNamed(source.id, "Channel 5 HD")
        val ch6 = channelNamed(source.id, "Channel 6 HD")
        repo.setChannelOverride(source.id, ch6.id, IptvChannelOverride(hidden = true))
        val rule = repo.newRule(source.id, "Nightly", ch5.id, ch5.name, anyChannel = true)
        rules.create(rule)
        val rows = pending()
        assertEquals(setOf(ch5.id), rows.map { it.channelId }.toSet())
        recorder.stop(rows.first().id)
        assertEquals(0, rules.expand(source.id))
        assertEquals(1, pending().size)
    }

    @Test
    fun keepLatestNDeletesOlderRecordingsOfTheRule(): Unit = runBlocking {
        val source = addSource()
        val rule = IptvRecordingRule("r1", source.id, "Nightly", "c", null, keepLast = 2, createdAtSec = 0)
        repo.saveRule(rule)
        dir.mkdirs()
        for (i in 0 until 4) {
            val file = File(dir, "$i.ts").apply { writeBytes(byteArrayOf(1)) }
            store.putRecording(
                IptvRecording(
                    "rec$i", source.id, "c", null, "Nightly $i", 1000L + i * 100, 1050L + i * 100,
                    IptvRecordingState.COMPLETED, path = file.path, bytes = 1, ruleId = "r1",
                ),
            )
        }
        assertEquals(2, recorder.enforceKeepLast(rule))
        assertEquals(setOf("rec2", "rec3"), store.recordings(source.id).map { it.id }.toSet())
        assertFalse(File(dir, "0.ts").exists())
        assertEquals(0, recorder.enforceKeepLast(rule.copy(keepLast = 0)))
    }

    @Test
    fun episodeKeys() {
        val p = IptvProgramme("g", 100, 200, "T")
        assertEquals("at:100", IptvSeriesRules.episodeKey(p))
        assertEquals("sub:pilot", IptvSeriesRules.episodeKey(p.copy(subTitle = " Pilot ")))
        assertEquals("ep:s01e02", IptvSeriesRules.episodeKey(p.copy(subTitle = "Pilot", episode = "S01E02")))
    }
}
