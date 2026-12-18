package org.siloserver.silo.common.iptv

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.iptv.live.numberChannels
import org.siloserver.silo.common.iptv.sync.IptvHttp
import org.siloserver.silo.common.iptv.sync.IptvSyncWorker

/**
 * A large source with the default test heap: 60k playlist entries and a
 * 200k-programme guide stream through files into the store in batches.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IptvLargeSourceTest {
    private val store = memoryIptvStore()
    private val dir = File(System.getProperty("java.io.tmpdir"), "iptv-large-${System.nanoTime()}").apply { mkdirs() }

    @AfterTest
    fun tearDown() {
        store.close()
        dir.deleteRecursively()
    }

    @Test
    fun sixtyThousandChannelsAndTwoHundredThousandProgrammes(): Unit = runBlocking {
        val nowSec = 1_795_000_000L
        val playlist = File(dir, "big.m3u")
        playlist.bufferedWriter().use { w ->
            w.write("#EXTM3U\n")
            for (i in 0 until 60_000) {
                w.write("#EXTINF:-1 tvg-id=\"c$i\" tvg-name=\"Channel $i\" tvg-logo=\"http://l.example/$i.png\" group-title=\"G${i % 40}\",Channel $i\n")
                w.write("http://s.example/live/$i.ts\n")
            }
        }
        val guide = File(dir, "big.xml")
        val start = nowSec / 3600 * 3600 - 24 * 3600
        guide.bufferedWriter().use { w ->
            w.write("<tv>")
            for (c in 0 until 500) w.write("<channel id=\"c$c\"><display-name>C $c</display-name></channel>")
            for (c in 0 until 500) {
                for (i in 0 until 400) {
                    val s = start + i * 1800L
                    w.write(
                        "<programme start=\"${FakeIptvProvider.xmltvTime(s)}\" stop=\"${FakeIptvProvider.xmltvTime(s + 1800)}\" channel=\"c$c\">" +
                            "<title>P $i</title><desc>Description $i of channel $c</desc></programme>",
                    )
                }
            }
            w.write("</tv>")
        }
        val source = IptvSource(
            id = "big",
            scopeKey = "scope",
            sortIndex = 0,
            enabled = true,
            createdAtMs = 0,
            config = IptvSourceConfig(
                type = IptvSourceType.M3U_FILE,
                name = "Big",
                m3uFilePath = playlist.absolutePath,
                epgUrls = listOf(guide.absolutePath),
                epgPastDays = 2,
                epgFutureDays = 14,
            ),
        )
        val worker = IptvSyncWorker(store, IptvHttp(), nowMs = { nowSec * 1000 })
        val began = System.currentTimeMillis()
        assertEquals(60_000, worker.importPlaylist(source))
        assertEquals(200_000, worker.importEpg(source))
        val elapsed = System.currentTimeMillis() - began
        assertEquals(60_000, store.channelCount(source.id))
        assertEquals(40, store.groups(source.id, IptvGroupKind.LIVE).size)
        assertEquals("c499", store.channel(source.id, store.channelIdsByEpg(source.id, setOf("c499")).single())!!.epgChannelId)
        val shown = numberChannels(store.channels(source.id))
        assertEquals(60_000, shown.map { it.number }.toSet().size)
        assertTrue(elapsed < 90_000, "imported in ${elapsed / 1000} s")
    }
}
