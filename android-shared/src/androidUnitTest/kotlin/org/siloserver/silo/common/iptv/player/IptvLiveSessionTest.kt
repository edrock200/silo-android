package org.siloserver.silo.common.iptv.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.iptv.IptvCatchupWindow
import org.siloserver.silo.common.iptv.IptvChannel
import org.siloserver.silo.common.iptv.IptvError
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvResult
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.IptvStreamRequest
import org.siloserver.silo.common.iptv.live.IptvCatchupMode

/** Port of Plezilo's `IptvLiveSession` rules: live edge, archive window, watch from start, recover. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IptvLiveSessionTest {
    private val now = 1_800_000_000_000L
    private var clock = now

    private fun channel(days: Int?) = IptvShownChannel(
        IptvChannel(
            sourceId = "src",
            id = "x1",
            name = "News",
            sortIndex = 0,
            catchupMode = if (days != null) IptvCatchupMode.XTREAM else IptvCatchupMode.NONE,
            catchupDays = days,
        ),
        "1",
    )

    private inner class FakeBackend(val days: Int?) : IptvLiveBackend {
        val catchupStarts = mutableListOf<Long>()
        override suspend fun liveStream(sourceId: String, channelId: String, recordRecent: Boolean) = IptvResult.Ok(
            IptvStreamRequest(
                "http://iptv.test/live/1.ts",
                mapOf("User-Agent" to "Box"),
                isLive = true,
                catchup = days?.let { IptvCatchupWindow(clock - it * 86_400_000L, clock, it) },
            ),
        )

        override suspend fun catchupUrl(sourceId: String, channelId: String, startEpochMs: Long, durationMs: Long?): String {
            catchupStarts += startEpochMs
            return "http://iptv.test/timeshift/${startEpochMs / 1000}.ts"
        }
    }

    private val alwaysUp = IptvStreamProbe { _, _ -> true }

    private suspend fun open(days: Int?, at: Long? = null, probe: IptvStreamProbe = alwaysUp, backend: FakeBackend = FakeBackend(days)) =
        IptvLiveSession.open(backend, channel(days), probe, at, nowMs = { clock })

    @Test
    fun liveChannelWithoutArchive() = runTest {
        val (session, point) = (open(null) as IptvResult.Ok).value
        assertTrue(point.isLive)
        assertEquals("http://iptv.test/live/1.ts", point.url)
        assertEquals(mapOf("User-Agent" to "Box"), point.headers)
        assertFalse(session.canTimeShift)
        assertNull(session.window())
        assertNull(session.timeline(0))
        assertNull(session.streamUrlAt(60_000))
        assertEquals("http://iptv.test/live/1.ts", session.streamUrlAt(null))
    }

    @Test
    fun aPointOutsideTheArchiveIsRefused() = runTest {
        val r = open(null, at = now - 3_600_000)
        assertEquals(IptvError.Invalid("outside the archive"), (r as IptvResult.Failed).error)
        val r2 = open(1, at = now - 2 * 86_400_000L)
        assertTrue(r2 is IptvResult.Failed)
    }

    @Test
    fun withinFortyFiveSecondsOfNowIsLive() = runTest {
        val backend = FakeBackend(2)
        val (session, point) = (open(2, at = now - 30_000, backend = backend) as IptvResult.Ok).value
        assertTrue(point.isLive)
        assertTrue(backend.catchupStarts.isEmpty())
        val window = session.window()!!
        // streamUrlAt(offset) counts from the window start; the end is live.
        assertEquals("http://iptv.test/live/1.ts", session.streamUrlAt(window.endEpochMs - window.startEpochMs - 10_000))
        val hourAgo = session.streamUrlAt(window.endEpochMs - window.startEpochMs - 3_600_000)
        assertEquals("http://iptv.test/timeshift/${(now - 3_600_000) / 1000}.ts", hourAgo)
    }

    @Test
    fun archiveStartAndTimeline() = runTest {
        val start = now - 2 * 3_600_000
        val (session, point) = (open(3, at = start) as IptvResult.Ok).value
        assertFalse(point.isLive)
        assertEquals(start, point.startedAtEpochMs)
        clock = now + 60_000
        val t = session.timeline(playerPositionMs = 600_000)!!
        assertEquals(now - 3 * 86_400_000L, t.windowStartEpochMs)
        assertEquals(clock, t.windowEndEpochMs)
        assertEquals(start + 600_000, t.positionEpochMs)
        assertFalse(t.isLive)
        assertEquals(clock - (start + 600_000), t.behindLiveMs)
        // Going live again.
        val live = session.streamAt(null)!!
        assertTrue(live.isLive)
        assertEquals(clock, session.timeline(0)!!.positionEpochMs)
    }

    @Test
    fun aPointBeforeTheWindowIsClampedToItsStart() = runTest {
        val backend = FakeBackend(1)
        val (session, _) = (open(1, backend = backend) as IptvResult.Ok).value
        val point = session.streamAt(now - 5 * 86_400_000L)!!
        assertEquals(now - 86_400_000L, point.startedAtEpochMs)
    }

    @Test
    fun watchFromStartUsesTheProgrammeStartInsideTheArchive() = runTest {
        val (session, _) = (open(1) as IptvResult.Ok).value
        val running = IptvProgramme("e", (now - 1_200_000) / 1000, (now + 600_000) / 1000, "Show")
        assertEquals(running.startSec * 1000, session.watchFromStartEpochMs(running))
        val tooOld = IptvProgramme("e", (now - 2 * 86_400_000L) / 1000, (now + 600_000) / 1000, "Long")
        assertNull(session.watchFromStartEpochMs(tooOld))
        assertNull(session.watchFromStartEpochMs(null))
        val (noArchive, _) = (open(null) as IptvResult.Ok).value
        assertNull(noArchive.watchFromStartEpochMs(running))
    }

    @Test
    fun recoverBacksOffAndProbesUntilTheStreamAnswers() = runTest {
        var probes = 0
        val probe = IptvStreamProbe { url, headers ->
            probes++
            assertEquals("http://iptv.test/live/1.ts", url)
            assertEquals("Box", headers["User-Agent"])
            probes >= 3
        }
        val (session, _) = (open(null, probe = probe) as IptvResult.Ok).value
        val result = async { session.recover() }
        advanceTimeBy(1_000); runCurrent()
        assertEquals(1, probes)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(2, probes)
        advanceTimeBy(3_999); runCurrent()
        assertEquals(2, probes)
        advanceTimeBy(1); runCurrent()
        assertTrue(result.await())
        assertEquals(3, session.attempts)
        session.onPlaying()
        assertEquals(0, session.attempts)
    }

    @Test
    fun recoverGivesUpAfterTheLastDelay() = runTest {
        val (session, _) = (open(null, probe = { _, _ -> false }) as IptvResult.Ok).value
        val result = async { session.recover() }
        advanceTimeBy(1_000 + 2_000 + 4_000 + 8_000 + 15_000); runCurrent()
        assertFalse(result.await())
        assertEquals(5, session.attempts)
    }

    @Test
    fun okHttpProbeSendsTheStreamHeadersAndReadsTheStatus() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("ts"))
        server.enqueue(MockResponse().setResponseCode(404))
        server.start()
        try {
            val probe = OkHttpStreamProbe(OkHttpClient())
            assertTrue(probe.answers(server.url("/live/1.ts").toString(), mapOf("Referer" to "http://iptv.test/")))
            val first = server.takeRequest()
            assertEquals("http://iptv.test/", first.getHeader("Referer"))
            assertEquals("Silo", first.getHeader("User-Agent"))
            assertNull(first.getHeader("Authorization"))
            assertFalse(probe.answers(server.url("/live/2.ts").toString(), emptyMap()))
            assertTrue(probe.answers("file:///data/rec.ts", emptyMap()))
        } finally {
            server.shutdown()
        }
        assertNotNull(server)
    }
}
