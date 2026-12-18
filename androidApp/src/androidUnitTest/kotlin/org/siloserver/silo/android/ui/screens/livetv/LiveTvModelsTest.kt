package org.siloserver.silo.android.ui.screens.livetv

import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.siloserver.silo.common.iptv.IptvChannel
import org.siloserver.silo.common.iptv.IptvGroup
import org.siloserver.silo.common.iptv.IptvGroupKind
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvShownChannel

class LiveTvModelsTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private fun p(start: Long, stop: Long, title: String = "t$start") = IptvProgramme("g", start, stop, title)

    @Test
    fun dayWindowIsLocalMidnightToMidnight() {
        val now = 1_700_000_000L // 2023-11-14T22:13:20Z
        val w = GuideLayout.dayWindow(now, 0, utc)
        assertEquals(1_699_920_000L, w.first)
        assertEquals(1_699_920_000L + 86_400 - 1, w.last)
        assertEquals(1_699_920_000L + 86_400, GuideLayout.dayWindow(now, 1, utc).first)
        assertEquals(1_699_920_000L - 86_400, GuideLayout.dayWindow(now, -1, utc).first)
    }

    @Test
    fun dayWindowFollowsDaylightSaving() {
        // 2024-03-31 in Berlin has 23 hours.
        val berlin = TimeZone.getTimeZone("Europe/Berlin")
        val noon = 1_711_879_200L // 2024-03-31T10:00:00Z
        val w = GuideLayout.dayWindow(noon, 0, berlin)
        assertEquals(23 * 3600L, w.last + 1 - w.first)
    }

    @Test
    fun slotsAreHalfHoursInsideTheWindow() {
        assertEquals(listOf(0L, 1800L, 3600L), GuideLayout.slots(0, 5400))
        assertEquals(listOf(1800L, 3600L), GuideLayout.slots(100, 5000))
    }

    @Test
    fun cellsClipTrimAndFillGaps() {
        val cells = GuideLayout.cells(
            listOf(p(-600, 1200, "a"), p(3000, 4000, "c"), p(1200, 2400, "b"), p(3500, 5000, "overlap"), p(9000, 9600, "after")),
            0,
            6000,
        )
        assertEquals(
            listOf(
                GuideCell(0, 1200, p(-600, 1200, "a")),
                GuideCell(1200, 2400, p(1200, 2400, "b")),
                GuideCell(2400, 3000, null),
                GuideCell(3000, 4000, p(3000, 4000, "c")),
                GuideCell(4000, 5000, p(3500, 5000, "overlap")),
                GuideCell(5000, 6000, null),
            ),
            cells,
        )
    }

    @Test
    fun cellsOfAnEmptyRowAreOneGap() {
        assertEquals(listOf(GuideCell(0, 100, null)), GuideLayout.cells(emptyList(), 0, 100))
        assertTrue(GuideLayout.cells(emptyList(), 100, 100).isEmpty())
    }

    @Test
    fun visibleKeepsOverlappingCells() {
        val cells = GuideLayout.cells(listOf(p(0, 100), p(100, 200), p(200, 300)), 0, 300)
        assertEquals(listOf(100L, 200L), GuideLayout.visible(cells, 150, 250).map { it.startSec })
    }

    @Test
    fun nowScrollStaysInsideTheWindow() {
        assertEquals(10_000L - 900, GuideLayout.nowScrollSec(10_000, 0, 86_400))
        assertEquals(0L, GuideLayout.nowScrollSec(100, 0, 86_400))
        assertEquals(86_400L - 1800, GuideLayout.nowScrollSec(86_399, 0, 86_400))
    }

    @Test
    fun dayOffsetsAreClamped() {
        assertEquals(listOf(-2, -1, 0, 1, 2, 3), GuideLayout.dayOffsets(2, 3))
        assertEquals(listOf(0), GuideLayout.dayOffsets(-1, 0))
    }

    private fun ch(source: String, id: String, group: String?) =
        IptvShownChannel(IptvChannel(sourceId = source, id = id, name = id, sortIndex = 0, group = group), id)

    @Test
    fun groupLabelsNameTheSourceOnlyForDuplicates() {
        val groups = listOf(
            IptvGroup("s1", IptvGroupKind.LIVE, "News", "News", 0),
            IptvGroup("s2", IptvGroupKind.LIVE, "News", "News", 0),
            IptvGroup("s1", IptvGroupKind.LIVE, "Sport", "Sport", 1, locked = true),
        )
        val entries = GroupBarModel.groupEntries(groups, mapOf("s1" to "Home", "s2" to "Away"))
        assertEquals(listOf("News · Home", "News · Away", "Sport"), entries.map { it.label })
        assertTrue(entries[2].locked)
    }

    @Test
    fun filtersResolveAndApply() {
        val all = listOf(ch("s1", "a", "News"), ch("s1", "b", "Sport"), ch("s2", "c", "News"))
        val entries = GroupBarModel.groupEntries(
            listOf(IptvGroup("s1", IptvGroupKind.LIVE, "News", "News", 0), IptvGroup("s2", IptvGroupKind.LIVE, "News", "News", 0)),
            emptyMap(),
        )
        val s1News = GroupBarModel.resolve("g:s1:News", entries)
        assertEquals(listOf("a"), GroupBarModel.apply(s1News, all, emptyList(), emptyList()).map { it.channel.id })
        assertSame(GroupFilter.All, GroupBarModel.resolve("g:gone:x", entries))
        assertSame(GroupFilter.Favorites, GroupBarModel.resolve("fav", entries))
        val favs = listOf(all[2])
        assertEquals(favs, GroupBarModel.apply(GroupFilter.Favorites, all, favs, emptyList()))
        assertEquals(all, GroupBarModel.apply(GroupFilter.All, all, favs, emptyList()))
    }

    @Test
    fun moveSwapsNeighboursAndIgnoresEdges() {
        val list = listOf(1, 2, 3)
        assertEquals(listOf(2, 1, 3), GroupBarModel.move(list, 1, -1))
        assertEquals(listOf(1, 3, 2), GroupBarModel.move(list, 1, 1))
        assertSame(list, GroupBarModel.move(list, 0, -1))
        assertSame(list, GroupBarModel.move(list, 2, 1))
    }

    @Test
    fun initialsAndSizes() {
        assertEquals("BO", initialsOf("BBC One"))
        assertEquals("CN", initialsOf("cnn"))
        assertEquals("?", initialsOf("  "))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("200 MB", formatBytes(200L * 1024 * 1024))
        assertNull(iptvLogoModel("file:///x.png"))
        assertEquals("https://logo.example/a.png", iptvLogoModel(" https://logo.example/a.png "))
    }
}
