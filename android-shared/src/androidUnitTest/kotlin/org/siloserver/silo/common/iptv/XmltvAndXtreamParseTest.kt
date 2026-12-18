package org.siloserver.silo.common.iptv

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.iptv.parse.XmltvChannel
import org.siloserver.silo.common.iptv.parse.XmltvEpisodeNumber
import org.siloserver.silo.common.iptv.parse.XmltvProgramme
import org.siloserver.silo.common.iptv.parse.XmltvStreamParser
import org.siloserver.silo.common.iptv.parse.parseXmltvNs
import org.siloserver.silo.common.iptv.parse.parseXmltvTime
import org.siloserver.silo.common.iptv.xtream.XtreamAccount
import org.siloserver.silo.common.iptv.xtream.XtreamApi
import org.siloserver.silo.common.iptv.xtream.XtreamCredentials
import org.siloserver.silo.common.iptv.xtream.xtreamMaybeBase64
import kotlinx.serialization.json.JsonObject

/** Ports of Plezilo's xmltv_parser tests and the Xtream listing/account parsing (Robolectric: android.util.Xml, Base64). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XmltvAndXtreamParseTest {

    private val sample = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE tv SYSTEM "xmltv.dtd">
<tv generator-info-name="test">
  <channel id="one.example">
    <display-name lang="en">Channel One</display-name>
    <display-name>One HD</display-name>
    <icon src="http://l.example/one.png" />
  </channel>
  <channel id="two.example"><display-name>Two &amp; Co</display-name></channel>
  <programme start="20261126183000 +0100" stop="20261126193000 +0100" channel="one.example">
    <title lang="en">News &amp; Weather</title>
    <sub-title>Evening</sub-title>
    <desc><![CDATA[Today's <b>headlines</b>.]]></desc>
    <category>News</category>
    <icon src="http://l.example/p.png"/>
    <episode-num system="xmltv_ns">2.4.0/1</episode-num>
    <episode-num system="onscreen">S03E05</episode-num>
    <rating system="VCHIP"><value>TV-PG</value></rating>
    <date>2026</date>
    <new/>
  </programme>
  <programme start="20261126173000" stop="20261126180000" channel="two.example">
    <title>Quiz</title>
    <episode-num system="xmltv_ns">.9.</episode-num>
  </programme>
  <programme start="202611261800 -0500" channel="two.example"><title>No stop</title></programme>
  <programme start="garbage" channel="two.example"><title>Bad</title></programme>
</tv>
"""

    private class Chunked(private val bytes: ByteArray, private val chunk: Int) : InputStream() {
        private var pos = 0
        override fun read(): Int = if (pos >= bytes.size) -1 else bytes[pos++].toInt() and 0xff
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= bytes.size) return -1
            val n = minOf(len, chunk, bytes.size - pos)
            System.arraycopy(bytes, pos, b, off, n)
            pos += n
            return n
        }
    }

    private fun parse(bytes: ByteArray, chunk: Int = Int.MAX_VALUE, keep: ((String, Long, Long) -> Boolean)? = null): Pair<List<XmltvChannel>, List<XmltvProgramme>> {
        val channels = ArrayList<XmltvChannel>()
        val programmes = ArrayList<XmltvProgramme>()
        XmltvStreamParser({ channels += it }, { programmes += it }, keep).parse(Chunked(bytes, chunk))
        return channels to programmes
    }

    @Test
    fun times() {
        assertEquals(IptvTime.epochSeconds(2026, 11, 26, 17, 30), parseXmltvTime("20261126183000 +0100"))
        assertEquals(IptvTime.epochSeconds(2026, 11, 27, 0, 0), parseXmltvTime("20261126183000 -0530"))
        assertEquals(IptvTime.epochSeconds(2026, 11, 26, 18, 30), parseXmltvTime("20261126183000"))
        assertEquals(IptvTime.epochSeconds(2026, 11, 26, 16, 30), parseXmltvTime("202611261830 +02:00"))
        assertNull(parseXmltvTime("garbage"))
        assertNull(parseXmltvTime(null))
        // Calendar arithmetic against java.time.
        for (sec in listOf(0L, 951_782_400L, 1_795_000_123L, 4_102_444_800L)) {
            val f = IptvTime.fields(sec)
            assertEquals(sec, IptvTime.epochSeconds(f[0], f[1], f[2], f[3], f[4], f[5]))
            assertEquals(java.time.Instant.ofEpochSecond(sec).toString().substring(0, 10), "${f[0]}-${IptvTime.two(f[1])}-${IptvTime.two(f[2])}")
        }
    }

    @Test
    fun xmltvNsIsZeroBased() {
        assertEquals(XmltvEpisodeNumber(3, 5, "S03E05"), parseXmltvNs("2.4.0/1"))
        assertEquals(XmltvEpisodeNumber(null, 10, "E10"), parseXmltvNs(".9."))
        assertEquals(XmltvEpisodeNumber(null, null, null), parseXmltvNs(""))
    }

    @Test
    fun readsChannelsProgrammesEntitiesAndCdata() {
        val (channels, programmes) = parse(sample.toByteArray())
        assertEquals(2, channels.size)
        assertEquals("one.example", channels[0].id)
        assertEquals(listOf("Channel One", "One HD"), channels[0].displayNames)
        assertEquals("http://l.example/one.png", channels[0].icon)
        assertEquals(listOf("Two & Co"), channels[1].displayNames)

        assertEquals(3, programmes.size, "the one with an unreadable start is skipped")
        val news = programmes[0]
        assertEquals("one.example", news.channel)
        assertEquals(IptvTime.epochSeconds(2026, 11, 26, 17, 30), news.start)
        assertEquals(3600, news.stop - news.start)
        assertEquals("News & Weather", news.title)
        assertEquals("Evening", news.subTitle)
        assertEquals("Today's <b>headlines</b>.", news.description)
        assertEquals("News", news.category)
        assertEquals("http://l.example/p.png", news.icon)
        assertEquals("S03E05", news.episode, "onscreen wins for the label")
        assertEquals(3, news.season)
        assertEquals(5, news.episodeNumber)
        assertEquals("TV-PG", news.rating)
        assertEquals(2026, news.year)
        assertEquals(true, news.isNew)
        assertEquals("E10", programmes[1].episode)
        assertEquals(3600, programmes[2].stop - programmes[2].start, "no stop: an hour")
    }

    @Test
    fun sameResultWhateverTheChunks() {
        val whole = parse(sample.toByteArray()).second.map { "${it.channel}${it.start}${it.title}" }
        val split = parse(sample.toByteArray(), chunk = 7).second.map { "${it.channel}${it.start}${it.title}" }
        assertEquals(whole, split)
    }

    @Test
    fun gzipByMagicBytes() {
        val (channels, programmes) = parse(FakeIptvProvider.gzip(sample), chunk = 64)
        assertEquals(2, channels.size)
        assertEquals(3, programmes.size)
    }

    @Test
    fun keepFilterSkipsEarly() {
        val (_, programmes) = parse(sample.toByteArray(), keep = { channel, _, _ -> channel == "one.example" })
        assertEquals(listOf("one.example"), programmes.map { it.channel })
    }

    @Test
    fun emptyAndMalformedBytes() {
        assertEquals(0, parse(ByteArray(0)).second.size)
        val bad = "<tv><programme start=\"20261126180000\" channel=\"c\"><title>Café ".toByteArray() +
            byteArrayOf(0xff.toByte(), 0xfe.toByte()) + "</title></programme></tv>".toByteArray()
        assertEquals(1, parse(bad).second.size)
    }

    // ---- Xtream ---------------------------------------------------------------------

    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray())

    @Test
    fun listingsWithLocalTimesUseTheServerOffset() {
        val data = Json.parseToJsonElement(
            """{"epg_listings":[{"title":"${b64("A")}","start":"2026-11-27 10:00:00","end":"2026-11-27 11:00:00"},
               {"title":"${b64("B")}","description":"${b64("Desc é")}","start_timestamp":"1795000000","stop_timestamp":"1795003600"}]}""",
        )
        val entries = XtreamApi.parseListings(data, serverOffsetSec = 3600)
        val a = entries.first { it.title == "A" }
        assertEquals(IptvTime.epochSeconds(2026, 11, 27, 9), a.start)
        assertEquals(3600, a.stop - a.start)
        val b = entries.first { it.title == "B" }
        assertEquals(1_795_000_000, b.start)
        assertEquals("Desc é", b.description)
    }

    @Test
    fun base64OnlyWhenItDecodes() {
        assertEquals("Hello", xtreamMaybeBase64(b64("Hello")))
        assertEquals("Plain title!", xtreamMaybeBase64("Plain title!"))
        assertEquals("", xtreamMaybeBase64(null))
    }

    @Test
    fun accountOffsetAndAuth() {
        val json = Json.parseToJsonElement(
            """{"user_info":{"auth":1,"status":"Active","exp_date":"1800000000","max_connections":"2","allowed_output_formats":["ts"]},
               "server_info":{"timestamp_now":1795000000,"time_now":"${FakeIptvProvider.localTime(1_795_000_000 + 3600 + 20)}"}}""",
        ) as JsonObject
        val account = XtreamAccount.fromJson(json)
        assertEquals(true, account.isActive)
        assertEquals(60, account.serverOffsetMinutes)
        assertEquals(1_800_000_000_000, account.expiresAtMs)
        assertEquals(2, account.maxConnections)
        val refused = XtreamAccount.fromJson(Json.parseToJsonElement("""{"user_info":{"auth":0}}""") as JsonObject)
        assertEquals(false, refused.auth)
    }

    @Test
    fun baseUrlNormalisation() {
        assertEquals("http://h.example", XtreamCredentials.normaliseBaseUrl("h.example"))
        assertEquals("http://h.example:8080", XtreamCredentials.normaliseBaseUrl("h.example:8080/"))
        assertEquals("https://h.example/sub", XtreamCredentials.normaliseBaseUrl("https://h.example/sub/player_api.php?username=a"))
        val fromM3u = XtreamCredentials.fromM3uUrl("http://h.example:81/get.php?username=u&password=p&type=m3u_plus")!!
        assertEquals("http://h.example:81", fromM3u.baseUrl)
        assertEquals("u", fromM3u.username)
        assertNull(XtreamCredentials.fromM3uUrl("http://h.example/list.m3u"))
    }
}
