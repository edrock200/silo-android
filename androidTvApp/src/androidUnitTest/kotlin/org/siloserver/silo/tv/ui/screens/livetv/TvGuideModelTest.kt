package org.siloserver.silo.tv.ui.screens.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.siloserver.silo.common.iptv.IptvChannelRef
import org.siloserver.silo.common.iptv.IptvGroup
import org.siloserver.silo.common.iptv.IptvGroupKind
import org.siloserver.silo.common.iptv.IptvProgramme

class TvGuideModelTest {
    private val h = 3600L
    private val base = 1_800_000_000L - Math.floorMod(1_800_000_000L, 1800L) // slot aligned

    private fun p(start: Long, stop: Long, title: String = "p$start") =
        IptvProgramme(epgChannelId = "c", startSec = start, stopSec = stop, title = title)

    @Test
    fun gapsAreFilledWithSlotAlignedEmptyCells() {
        val cells = TvGuideLayout.cells(listOf(p(base + h, base + 2 * h)), base, base + 3 * h)
        assertEquals(listOf(base, base + 1800, base + h, base + 2 * h, base + 2 * h + 1800), cells.map { it.startSec })
        assertNull(cells[0].programme)
        assertEquals("p${base + h}", cells[2].programme?.title)
        // Contiguous: every cell starts where the previous ended.
        cells.zipWithNext().forEach { (a, b) -> assertEquals(a.stopSec, b.startSec) }
    }

    @Test
    fun overlappingProgrammesAreTrimmedNotDropped() {
        val cells = TvGuideLayout.cells(listOf(p(base, base + h), p(base + 1800, base + 2 * h)), base, base + 2 * h)
        assertEquals(2, cells.size)
        assertEquals(base + h, cells[1].startSec)
        assertEquals(base + 2 * h, cells[1].stopSec)
    }

    @Test
    fun cellAtFindsTheContainingCellOrAGap() {
        val cells = TvGuideLayout.cells(listOf(p(base, base + 5400)), base, base + 2 * h)
        assertEquals(base, TvGuideLayout.cellAt(cells, base + 100).startSec)
        val gap = TvGuideLayout.cellAt(emptyList(), base + 2000)
        assertEquals(base + 1800, gap.startSec)
        assertNull(gap.programme)
    }

    @Test
    fun rightMovesToTheNextCellAndScrollsNearTheEdge() {
        val cell = TvGuideCell(base, base + 1800, null)
        val move = TvGuideLayout.moveRight(cell, base, Long.MAX_VALUE)!!
        assertEquals(base + 1800, move.anchorSec)
        assertEquals(base, move.viewStartSec)
        val late = TvGuideCell(base + h, base + 2 * h, null)
        val scrolled = TvGuideLayout.moveRight(late, base, Long.MAX_VALUE)!!
        assertTrue(scrolled.viewStartSec > base)
        assertTrue(scrolled.anchorSec >= scrolled.viewStartSec)
        assertNull(TvGuideLayout.moveRight(late, base, base + 2 * h))
    }

    @Test
    fun leftShowsTheStartOfACutCellThenThePreviousOne() {
        val cells = TvGuideLayout.cells(listOf(p(base - 3 * h, base + h)), base - 4 * h, base + 4 * h)
        val long = TvGuideLayout.cellAt(cells, base)
        val move = TvGuideLayout.moveLeft(long, { TvGuideLayout.cellAt(cells, it) }, base, base - 10 * h)!!
        assertEquals(base - 2 * h, move.viewStartSec) // one span back
        assertEquals(base - 2 * h, move.anchorSec)
        val next = TvGuideLayout.moveLeft(TvGuideCell(base + h, base + 2 * h, null), { TvGuideLayout.cellAt(cells, it) }, base, base - 10 * h)!!
        assertEquals(base, next.anchorSec)
        assertEquals(base, next.viewStartSec)
        assertNull(TvGuideLayout.moveLeft(TvGuideCell(base, base + 1800, null), { TvGuideLayout.cellAt(cells, it) }, base, base))
    }

    @Test
    fun visibleSpanClipsToTheWindow() {
        val span = TvGuideLayout.visibleSpan(TvGuideCell(base - 1800, base + 1800, null), base)
        assertEquals(0L to 1800L, span)
        assertNull(TvGuideLayout.visibleSpan(TvGuideCell(base + 3 * h, base + 4 * h, null), base))
    }

    @Test
    fun scrollTargetKeepsTheRowOnScreen() {
        assertNull(TvGuideLayout.scrollTarget(5, 3, 6))
        assertEquals(2, TvGuideLayout.scrollTarget(2, 3, 6))
        assertEquals(4, TvGuideLayout.scrollTarget(9, 3, 6))
    }

    @Test
    fun windowAtNowStartsAtTheSlotOrHalfAnHourBackWhenItJustBegan() {
        assertEquals(base, TvGuideLayout.windowAtNow(base + 900))
        assertEquals(base - 1800, TvGuideLayout.windowAtNow(base + 60))
        assertEquals(4, TvGuideLayout.slotLabels(base).size)
    }

    @Test
    fun groupBarListsFixedFiltersThenGroupsAndNamesRepeatedOnes() {
        val groups = listOf(
            IptvGroup("a", IptvGroupKind.LIVE, "News", "News", 0, count = 3),
            IptvGroup("b", IptvGroupKind.LIVE, "News", "News", 0, count = 2),
            IptvGroup("a", IptvGroupKind.LIVE, "Sport", "Sport", 1),
        )
        val chips = TvLiveGroups.chips(groups, mapOf("a" to "One", "b" to "Two"))
        assertEquals(listOf(TvLiveFilter.All, TvLiveFilter.Favorites, TvLiveFilter.Recents), chips.take(3).map { it.filter })
        assertEquals(listOf("News · One", "News · Two", "Sport"), chips.drop(3).map { it.label })
        assertEquals(TvLiveFilter.All, TvLiveGroups.valid(TvLiveFilter.Group("c", "X"), chips))
        val g = TvLiveFilter.Group("a", "Sport: live")
        assertEquals(g, TvLiveFilter.parse(g.key))
    }

    @Test
    fun movedAndRowsWindow() {
        assertEquals(listOf(2, 1, 3), listOf(1, 2, 3).moved(1, -1))
        assertEquals(listOf(1, 2, 3), listOf(1, 2, 3).moved(0, -1))
        val refs = (0 until 100).map { IptvChannelRef("s", "c$it") }
        val window = rowsWindow(refs, 10, 15, buffer = 2)
        assertEquals("c8", window.first().channelId)
        assertEquals("c17", window.last().channelId)
        assertTrue(rowsWindow(emptyList(), 0, 0).isEmpty())
    }

    @Test
    fun liveTvTabSitsBeforeForYouOnlyWhenShown() {
        val shown = org.siloserver.silo.tv.ui.shell.visibleTvRoots(emptyList(), showLiveTv = true)
        assertEquals(
            listOf(
                org.siloserver.silo.tv.ui.shell.TvRootDestination.Home,
                org.siloserver.silo.tv.ui.shell.TvRootDestination.LiveTv,
                org.siloserver.silo.tv.ui.shell.TvRootDestination.ForYou,
                org.siloserver.silo.tv.ui.shell.TvRootDestination.Calendar,
            ),
            shown,
        )
        assertTrue(org.siloserver.silo.tv.ui.shell.TvRootDestination.LiveTv !in org.siloserver.silo.tv.ui.shell.visibleTvRoots(emptyList()))
    }
}
