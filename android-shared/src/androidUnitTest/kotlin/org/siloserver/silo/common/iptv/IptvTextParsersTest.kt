package org.siloserver.silo.common.iptv

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import org.siloserver.silo.common.iptv.live.IptvCatchup
import org.siloserver.silo.common.iptv.live.IptvCatchupMode
import org.siloserver.silo.common.iptv.parse.IptvEpgMatch
import org.siloserver.silo.common.iptv.parse.IptvEpgMatcher
import org.siloserver.silo.common.iptv.parse.IptvFormatException
import org.siloserver.silo.common.iptv.parse.JsonArraySplitter
import org.siloserver.silo.common.iptv.parse.M3uEntry
import org.siloserver.silo.common.iptv.parse.M3uHeader
import org.siloserver.silo.common.iptv.parse.M3uStreamParser
import org.siloserver.silo.common.iptv.parse.normaliseChannelName
import org.siloserver.silo.common.iptv.sync.IptvSyncWorker
import org.siloserver.silo.common.iptv.live.numberChannels

/** Ports of Plezilo's m3u_parser, json_array_splitter, iptv_catchup and numbering tests (plain JVM). */
class IptvTextParsersTest {

    private fun parse(text: String): Pair<M3uHeader, List<M3uEntry>> {
        val entries = ArrayList<M3uEntry>()
        val header = M3uStreamParser.parse(ByteArrayInputStream(text.toByteArray())) { entries += it }
        return header to entries
    }

    // ---- M3U ----------------------------------------------------------------------

    @Test
    fun m3uHeaderGuidesAndCatchupDefaults() {
        val (header, _) = parse(
            "#EXTM3U url-tvg=\"http://a.example/epg.xml,http://b.example/epg.xml.gz\" x-tvg-url=\"http://c.example/g.xml\" " +
                "catchup=\"append\" catchup-source=\"?utc={utc}\" catchup-days=\"7\" tvg-shift=\"-1.5\"\n#EXTINF:-1,One\nhttp://s.example/1\n",
        )
        assertEquals(listOf("http://a.example/epg.xml", "http://b.example/epg.xml.gz", "http://c.example/g.xml"), header.epgUrls)
        assertEquals("append", header.catchup)
        assertEquals("?utc={utc}", header.catchupSource)
        assertEquals(7, header.catchupDays)
        assertEquals(-1.5, header.tvgShift)
    }

    @Test
    fun m3uEveryAttribute() {
        val e = parse(
            "#EXTM3U\n#EXTINF:-1 tvg-id=\"bbc1.uk\" tvg-name=\"BBC One\" tvg-logo=\"http://l.example/bbc.png\" tvg-chno=\"101\" " +
                "group-title=\"UK, General\" tvg-shift=\"1\" catchup=\"flussonic\" catchup-days=\"3\" " +
                "catchup-source=\"http://x.example/{utc}\" radio=\"false\",BBC One HD\nhttp://s.example/bbc1.m3u8\n",
        ).second.single()
        assertEquals("bbc1.uk", e.tvgId)
        assertEquals("BBC One", e.tvgName)
        assertEquals("http://l.example/bbc.png", e.tvgLogo)
        assertEquals("101", e.tvgChno)
        assertEquals("UK, General", e.group, "a comma inside quotes is not the title separator")
        assertEquals(1.0, e.tvgShift)
        assertEquals("flussonic", e.catchup)
        assertEquals(3, e.catchupDays)
        assertEquals("http://x.example/{utc}", e.catchupSource)
        assertFalse(e.isRadio)
        assertEquals("BBC One HD", e.title)
        assertEquals(-1.0, e.duration)
        assertEquals("http://s.example/bbc1.m3u8", e.url)
    }

    @Test
    fun m3uUnquotedSingleQuotedGluedAndCommaInTitle() {
        val e = parse("#EXTINF:-1tvg-id=abc group-title='Kids' radio=true,News, Weather & Sport\nhttp://s.example/a\n").second.single()
        assertEquals("abc", e.tvgId)
        assertEquals("Kids", e.group)
        assertTrue(e.isRadio)
        assertEquals("News, Weather & Sport", e.title)
    }

    @Test
    fun m3uBomCrlfBlankLinesNoHeader() {
        val entries = parse("﻿#EXTINF:0 tvg-id=\"x\",First\r\n\r\nhttp://s.example/1\r\n#EXTINF:-1,Second\r\nhttp://s.example/2").second
        assertEquals(listOf("First", "Second"), entries.map { it.title })
        assertEquals("http://s.example/1", entries.first().url)
        assertEquals("http://s.example/2", entries.last().url)
    }

    @Test
    fun m3uExtGrp() {
        val entries = parse("#EXTINF:-1,A\n#EXTGRP:Movies\nhttp://s.example/a\n#EXTINF:-1 group-title=\"G\",B\n#EXTGRP:X\nhttp://s.example/b\n").second
        assertEquals("Movies", entries[0].group)
        assertEquals("G", entries[1].group)
    }

    @Test
    fun m3uHeadersFromVlcoptKodipropAndSuffix() {
        val e = parse(
            "#EXTINF:-1,A\n#EXTVLCOPT:http-user-agent=VLC/3\n#EXTVLCOPT:http-referrer=http://ref.example/\n" +
                "#EXTVLCOPT:http-origin=http://origin.example\n#KODIPROP:inputstream.adaptive.stream_headers=Cookie=a%3Db&X-Custom=1\n" +
                "#KODIPROP:inputstream.adaptive.license_type=clearkey\n" +
                "http://s.example/a.m3u8|User-Agent=Override%2F2&Referer=http%3A%2F%2Fr2.example%2F\n",
        ).second.single()
        assertEquals("http://s.example/a.m3u8", e.url)
        assertEquals("Override/2", e.headers["User-Agent"])
        assertEquals("http://r2.example/", e.headers["Referer"])
        assertEquals("http://origin.example", e.headers["Origin"])
        assertEquals("a=b", e.headers["Cookie"])
        assertEquals("1", e.headers["X-Custom"])
        assertEquals("clearkey", e.kodiProps["inputstream.adaptive.license_type"])
    }

    @Test
    fun m3uDirectivesDoNotLeak() {
        val entries = parse("#EXTINF:-1 group-title=\"A\",One\n#EXTVLCOPT:http-user-agent=UA\nhttp://s.example/1\n#EXTINF:-1,Two\nhttp://s.example/2\n").second
        assertTrue(entries[1].headers.isEmpty())
        assertNull(entries[1].group)
    }

    @Test
    fun m3uEntryWithoutExtinfNamedAfterUrl() {
        assertEquals("stream.ts", parse("http://s.example/path/stream.ts\n").second.single().displayName)
    }

    @Test
    fun m3uStreams60kEntries() {
        val lines = object : java.util.Enumeration<InputStream> {
            var i = -1
            override fun hasMoreElements() = i < 60_000
            override fun nextElement(): InputStream {
                val text = if (i < 0) "#EXTM3U url-tvg=\"http://g.example/epg.xml\"\n" else
                    "#EXTINF:-1 tvg-id=\"c$i\" tvg-name=\"Channel $i\" tvg-logo=\"http://l.example/$i.png\" group-title=\"G${i % 40}\",Channel $i\nhttp://s.example/live/$i.ts\n"
                i++
                return ByteArrayInputStream(text.toByteArray())
            }
        }
        var count = 0
        var last: String? = null
        val header = M3uStreamParser.parse(SequenceInputStream(lines)) { count++; last = it.tvgId }
        assertEquals(60_000, count)
        assertEquals("c59999", last)
        assertEquals(listOf("http://g.example/epg.xml"), header.epgUrls)
    }

    @Test
    fun whatCountsAsAMovieFile() {
        fun entry(url: String, group: String? = null) =
            M3uEntry(url = url, title = "x", attributes = if (group == null) emptyMap() else mapOf("group-title" to group))
        assertTrue(IptvSyncWorker.looksLikeMovie(entry("http://h.example/a/b.MP4?token=1")))
        assertFalse(IptvSyncWorker.looksLikeMovie(entry("http://h.example/a/b.ts", "Movies")))
        assertTrue(IptvSyncWorker.looksLikeMovie(entry("http://h.example/a/b", "Series EN")))
        assertFalse(IptvSyncWorker.looksLikeMovie(entry("http://h.example/a/b", "Moviestar TV")))
        assertFalse(IptvSyncWorker.looksLikeMovie(entry("http://h.example/a/b", "News")))
    }

    // ---- JSON splitter --------------------------------------------------------------

    private fun split(text: String, size: Int = 1): List<JsonElement> {
        val bytes = text.toByteArray()
        val splitter = JsonArraySplitter()
        val out = ArrayList<JsonElement>()
        var i = 0
        while (i < bytes.size) {
            val end = minOf(i + size, bytes.size)
            out += splitter.add(bytes.copyOfRange(i, end))
            i = end
        }
        splitter.close()
        return out
    }

    private val tricky =
        " \n[ {\"name\": \"A [bracket] {brace}\", \"q\": \"say \\\"hi\\\"\", \"nested\": {\"list\": [1, [2, {\"x\": \"]\"}]]}},\n" +
            "  {\"name\": \"back\\\\slash\\\\\", \"u\": \"\\u00e9t\\u00e9\", \"emoji\": \"Ünïcödé 🎬 日本\"},\n" +
            "  [1, 2], \"a string\", 42, -1.5e3, true, false, null ]  "

    @Test
    fun jsonEveryElementWhateverTheChunkSize() {
        val expected = (Json.parseToJsonElement(tricky) as JsonArray).toList()
        for (size in listOf(1, 2, 3, 5, 7, 64, 100_000)) assertEquals(expected, split(tricky, size), "chunk size $size")
    }

    @Test
    fun jsonMultiByteAcrossChunks() {
        val text = "[{\"t\": \"日本語のタイトル 🎬\"}, {\"t\": \"é\"}]"
        val expected = (Json.parseToJsonElement(text) as JsonArray).toList()
        for (size in 1 until 8) assertEquals(expected, split(text, size))
    }

    @Test
    fun jsonEmptyAndScalarsYieldNothing() {
        for (text in listOf("[]", " [ ] ", "{}", "null", "", "   ", "false", "0", "\"text\"")) assertTrue(split(text).isEmpty(), text)
    }

    @Test
    fun jsonObjectKeyedByIndex() {
        val got = split("{\"0\": {\"id\": 1}, \"1\": {\"id\": \"x,}\"}, \"2\\\"\": [3]}", 2)
        assertEquals(listOf(Json.parseToJsonElement("{\"id\":1}"), Json.parseToJsonElement("{\"id\":\"x,}\"}"), Json.parseToJsonElement("[3]")), got)
    }

    @Test
    fun jsonBomSkipped() {
        val splitter = JsonArraySplitter()
        assertEquals(listOf(Json.parseToJsonElement("1")), splitter.add(byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + "[1]".toByteArray()))
        splitter.close()
    }

    @Test
    fun jsonTruncatedFailsOnClose() {
        val splitter = JsonArraySplitter()
        assertEquals(listOf(Json.parseToJsonElement("{\"a\": 1}")), splitter.add("[{\"a\": 1}, {\"b\": \"unfinish".toByteArray()))
        assertFailsWith<IptvFormatException> { splitter.close() }
        val cut = JsonArraySplitter().apply { add("[1, 2".toByteArray()) }
        assertFailsWith<IptvFormatException> { cut.close() }
    }

    @Test
    fun jsonHtmlIsNotJson() {
        assertFailsWith<IptvFormatException> { JsonArraySplitter().add("<html>error</html>".toByteArray()) }
    }

    @Test
    fun jsonStopsAtEndOfList() {
        val splitter = JsonArraySplitter()
        assertEquals(listOf(Json.parseToJsonElement("1")), splitter.add("[1] trailing garbage [2]".toByteArray()))
        assertTrue(splitter.done)
        splitter.close()
    }

    // ---- catch-up -----------------------------------------------------------------

    private val start = IptvTime.epochSeconds(2026, 11, 26, 18, 30, 5)
    private val now = IptvTime.epochSeconds(2026, 11, 26, 19, 0)
    private val duration = 45 * 60L

    private fun build(mode: IptvCatchupMode, url: String, source: String? = null) =
        IptvCatchup.build(mode, url, source, start, duration, now, catchupId = "abc")

    @Test
    fun catchupModesParse() {
        assertEquals(IptvCatchupMode.DEFAULT, IptvCatchupMode.parse("default"))
        assertEquals(IptvCatchupMode.APPEND, IptvCatchupMode.parse("APPEND"))
        assertEquals(IptvCatchupMode.SHIFT, IptvCatchupMode.parse("shift"))
        assertEquals(IptvCatchupMode.SHIFT, IptvCatchupMode.parse("timeshift"))
        assertEquals(IptvCatchupMode.FLUSSONIC, IptvCatchupMode.parse("flussonic-hls"))
        assertEquals(IptvCatchupMode.FLUSSONIC, IptvCatchupMode.parse("fs"))
        assertEquals(IptvCatchupMode.XTREAM, IptvCatchupMode.parse("xc"))
        assertEquals(IptvCatchupMode.NONE, IptvCatchupMode.parse("vod"))
        assertEquals(IptvCatchupMode.NONE, IptvCatchupMode.parse(null))
    }

    @Test
    fun catchupDefaultTemplateWithEveryPlaceholder() {
        val url = build(
            IptvCatchupMode.DEFAULT,
            "http://s.example/live/1.m3u8",
            "http://a.example/arc/{Y}/{m}/{d}/{H}-{M}-{S}.ts?s={utc}&e={utcend}&now={lutc}&d={duration}&dm={duration:60}" +
                "&o={offset}&f={utc:Y-m-d}&b=\${start}&x={(b)YmdHMS}&z={(e)YmdHM}&id={catchup-id}",
        )
        assertEquals(
            "http://a.example/arc/2026/11/26/18-30-05.ts?s=$start&e=${start + 2700}&now=$now&d=2700&dm=45" +
                "&o=${now - start}&f=2026-11-26&b=$start&x=20261126183005&z=202611261915&id=abc",
            url,
        )
    }

    @Test
    fun catchupDefaultRelativeSourceRidesOnTheChannelUrl() {
        assertEquals("http://s.example/1.m3u8?token=t&utc=$start", build(IptvCatchupMode.DEFAULT, "http://s.example/1.m3u8?token=t", "utc={utc}"))
        assertNull(build(IptvCatchupMode.DEFAULT, "http://s.example/1", null))
    }

    @Test
    fun catchupAppendShiftFlussonic() {
        assertEquals("http://s.example/1.m3u8?start=$start&dur=2700", build(IptvCatchupMode.APPEND, "http://s.example/1.m3u8", "?start={utc}&dur={duration}"))
        assertEquals("http://s.example/1.ts?utc=$start&lutc=$now", build(IptvCatchupMode.SHIFT, "http://s.example/1.ts"))
        assertEquals("http://s.example/1.ts?a=1&utc=$start&lutc=$now", build(IptvCatchupMode.SHIFT, "http://s.example/1.ts?a=1"))
        assertEquals("http://f.example/ch1/index-$start-2700.m3u8?token=x", build(IptvCatchupMode.FLUSSONIC, "http://f.example/ch1/index.m3u8?token=x"))
        assertEquals("http://f.example/ch1/video-$start-2700.m3u8", build(IptvCatchupMode.FLUSSONIC, "http://f.example/ch1/video.m3u8"))
        assertEquals("http://f.example/ch1/timeshift_abs-$start.ts?token=x", build(IptvCatchupMode.FLUSSONIC, "http://f.example/ch1/mpegts?token=x"))
        assertNull(build(IptvCatchupMode.NONE, "http://s.example/1.ts"))
    }

    @Test
    fun catchupXtream() {
        assertEquals("http://x.example:8080/timeshift/user/pass/45/2026-11-26:18-30/123.ts", build(IptvCatchupMode.XTREAM, "http://x.example:8080/live/user/pass/123.ts"))
        assertEquals("http://x.example/timeshift/user/pass/45/2026-11-26:18-30/123.ts", build(IptvCatchupMode.XTREAM, "http://x.example/user/pass/123"))
        assertNull(build(IptvCatchupMode.XTREAM, "http://x.example/123.ts"))
        assertEquals(
            "http://x.example/timeshift/u%40x/p%2Fw/31/2026-11-26:19-30/9.ts",
            IptvCatchup.xtreamTimeshiftUrl("http://x.example", "u@x", "p/w", "9", start, 30 * 60 + 1L, serverOffsetSec = 3600),
        )
        assertEquals(
            "http://x.example/streaming/timeshift.php?username=u&password=p&stream=9&start=2026-11-26:18-30&duration=45",
            IptvCatchup.xtreamTimeshiftUrl("http://x.example", "u", "p", "9", start, duration, phpRoute = true),
        )
    }

    // ---- matching and numbering ------------------------------------------------------

    @Test
    fun channelNamesNormalise() {
        assertEquals("bbcone", normaliseChannelName("BBC One HD"))
        assertEquals("bbcone", normaliseChannelName("UK: BBC ONE (1080p)"))
        assertEquals("bbcone", normaliseChannelName("bbc.one"))
        assertEquals("teleandplus", normaliseChannelName("Télé & +"))
    }

    @Test
    fun guideMatchingOrder() {
        val matcher = IptvEpgMatcher(listOf("BBC1.uk", "two"), mapOf("channeltwo" to "two"))
        assertEquals("m" to IptvEpgMatch.MANUAL, matcher.match(manual = "m", tvgId = "bbc1.uk"))
        assertEquals("BBC1.uk" to IptvEpgMatch.TVG_ID, matcher.match(tvgId = "bbc1.uk"))
        assertEquals("two" to IptvEpgMatch.NAME, matcher.match(tvgId = "nope", title = "UK: Channel Two HD"))
        assertEquals(null to IptvEpgMatch.NONE, matcher.match(title = "Other"))
    }

    @Test
    fun numberChannelsKeepsExplicitNumbersAndFillsAfterTheHighest() {
        fun ch(id: String, number: String? = null, playlist: String? = null) =
            IptvChannel(sourceId = "s", id = id, name = id, sortIndex = 0, number = number, playlistNumber = playlist)
        val numbered = numberChannels(listOf(ch("a", playlist = "5"), ch("b"), ch("c", number = "2"), ch("d", playlist = "5")))
        assertEquals(listOf("5", "6", "2", "7"), numbered.map { it.number }, "a duplicate number is renumbered")
        val automatic = numberChannels(listOf(ch("a", playlist = "5"), ch("b"), ch("c", number = "2"))) { IptvChannelNumbering.AUTOMATIC }
        assertEquals(listOf("3", "4", "2"), automatic.map { it.number })
    }

    @Test
    fun itemIdsRoundTrip() {
        for (id in listOf("m123", "s9", "s9.2", "e9.44", "cabc", "rxyz")) assertEquals(id, IptvItemId.parse(id).toString())
        assertNull(IptvItemId.parse("e9"))
        assertEquals(IptvItemId.Season("9", 2), IptvItemId.parse("s9.2"))
    }

    @Test
    fun redactorHidesAddressesAndSecrets() {
        IptvRedactor.register("s3cretpass")
        assertEquals("failed <address> with <redacted>", IptvRedactor.redact("failed http://h.example/live/u/p/1.ts with s3cretpass"))
    }
}
