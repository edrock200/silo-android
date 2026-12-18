package org.siloserver.silo.tv.ui.screens.livetv

import org.siloserver.silo.common.iptv.IptvChannelRef
import org.siloserver.silo.common.iptv.IptvGroup
import org.siloserver.silo.common.iptv.IptvProgramme

/**
 * One box of a guide row: a programme, or a gap without guide information
 * ([programme] null, slot-aligned). Times are epoch SECONDS.
 */
data class TvGuideCell(val startSec: Long, val stopSec: Long, val programme: IptvProgramme?) {
    operator fun contains(sec: Long): Boolean = sec in startSec until stopSec
}

/**
 * The guide grid's geometry and D-pad maths, free of Compose so it can be
 * unit-tested. The grid's cursor is a row and an anchor time: the focused
 * cell is the one of that row containing the anchor, so moving up or down
 * keeps the time and Left/Right only need the focused cell's bounds (rows
 * whose guide is not loaded yet still move by 30-minute gaps).
 */
object TvGuideLayout {
    const val SLOT_SEC = 30L * 60
    /** What the grid shows at once. */
    const val SPAN_SEC = 2L * 60 * 60
    /** Programmes shorter than this are still given a cell. */
    private const val MIN_CELL_SEC = 60L

    fun floorSlot(sec: Long): Long = sec - Math.floorMod(sec, SLOT_SEC)

    /**
     * The cells of a row over [fromSec, toSec): the programmes overlapping it
     * (overlaps trimmed: a programme starting before the previous one ended
     * begins at that end) with every gap filled by slot-aligned empty cells.
     */
    fun cells(programmes: List<IptvProgramme>, fromSec: Long, toSec: Long): List<TvGuideCell> {
        if (toSec <= fromSec) return emptyList()
        val out = ArrayList<TvGuideCell>()
        var cursor = floorSlot(fromSec)
        val sorted = programmes.asSequence()
            .filter { it.stopSec > fromSec && it.startSec < toSec }
            .sortedBy { it.startSec }
        for (p in sorted) {
            val start = maxOf(p.startSec, cursor)
            val stop = maxOf(p.stopSec, start + MIN_CELL_SEC)
            if (stop <= cursor) continue
            if (start > cursor) addGaps(out, cursor, start)
            out += TvGuideCell(start, stop, p)
            cursor = stop
        }
        if (cursor < toSec) addGaps(out, cursor, toSec)
        return out
    }

    private fun addGaps(out: MutableList<TvGuideCell>, from: Long, to: Long) {
        var t = from
        while (t < to) {
            val next = minOf(floorSlot(t) + SLOT_SEC, to)
            out += TvGuideCell(t, next, null)
            t = next
        }
    }

    /** The cell of [cells] that contains [sec], else a 30-minute gap around it. */
    fun cellAt(cells: List<TvGuideCell>, sec: Long): TvGuideCell {
        var lo = 0
        var hi = cells.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = cells[mid]
            when {
                sec < c.startSec -> hi = mid - 1
                sec >= c.stopSec -> lo = mid + 1
                else -> return c
            }
        }
        val start = floorSlot(sec)
        return TvGuideCell(start, start + SLOT_SEC, null)
    }

    /** Where a cell is drawn inside the window: offset and width in seconds, or null when outside. */
    fun visibleSpan(cell: TvGuideCell, viewStartSec: Long, spanSec: Long = SPAN_SEC): Pair<Long, Long>? {
        val viewEnd = viewStartSec + spanSec
        val start = maxOf(cell.startSec, viewStartSec)
        val stop = minOf(cell.stopSec, viewEnd)
        if (stop <= start) return null
        return (start - viewStartSec) to (stop - start)
    }

    /** The anchor a cell is entered with: its start, or the window's start when it began earlier. */
    fun anchorFor(cell: TvGuideCell, viewStartSec: Long): Long = maxOf(cell.startSec, viewStartSec)

    /**
     * Right from [current]: the next cell begins at its end. Returns the new
     * anchor and window start (the window moves when the next cell starts at
     * or near its right edge, never past [maxSec]).
     */
    fun moveRight(current: TvGuideCell, viewStartSec: Long, maxSec: Long, spanSec: Long = SPAN_SEC): Move? {
        val anchor = current.stopSec
        if (anchor >= maxSec) return null
        val viewEnd = viewStartSec + spanSec
        val view = when {
            // Less than a quarter hour of the next cell would show: bring it in.
            anchor > viewEnd - SLOT_SEC / 2 -> floorSlot(anchor) - SLOT_SEC.coerceAtMost(spanSec / 4)
            else -> viewStartSec
        }.coerceAtLeast(viewStartSec)
        return Move(anchor, view)
    }

    /**
     * Left from [current]: the previous cell ends at its start. A window
     * already showing the start of [current] moves back by up to a span; the
     * new anchor is that cell's start or the new window start.
     */
    fun moveLeft(
        current: TvGuideCell,
        previous: (Long) -> TvGuideCell,
        viewStartSec: Long,
        minSec: Long,
        spanSec: Long = SPAN_SEC,
    ): Move? {
        if (current.startSec <= minSec) return null
        // A cell cut by the window's left edge first scrolls back to show its start.
        if (current.startSec < viewStartSec) {
            val view = maxOf(floorSlot(maxOf(current.startSec, viewStartSec - spanSec)), floorSlot(minSec))
            return Move(maxOf(current.startSec, view), view)
        }
        val prev = previous(current.startSec - 1)
        // Still on screen for a quarter hour or more: the window stays.
        val view = if (prev.startSec < viewStartSec && prev.stopSec - viewStartSec < SLOT_SEC / 2) {
            maxOf(floorSlot(maxOf(prev.startSec, viewStartSec - spanSec)), floorSlot(minSec))
        } else {
            viewStartSec
        }
        return Move(maxOf(prev.startSec, view, minSec), view)
    }

    data class Move(val anchorSec: Long, val viewStartSec: Long)

    /** The rows to keep on screen so [row] is visible ([firstVisible], [visibleCount] rows shown). */
    fun scrollTarget(row: Int, firstVisible: Int, visibleCount: Int): Int? {
        val count = visibleCount.coerceAtLeast(1)
        return when {
            row < firstVisible -> row
            row >= firstVisible + count -> row - count + 1
            else -> null
        }
    }

    /** Slot starts drawn in the time header of a window. */
    fun slotLabels(viewStartSec: Long, spanSec: Long = SPAN_SEC): List<Long> {
        val first = floorSlot(viewStartSec)
        return generateSequence(first) { it + SLOT_SEC }.takeWhile { it < viewStartSec + spanSec }.toList()
    }

    /** The window that starts the guide at "now": the current slot, half an hour back when it just began. */
    fun windowAtNow(nowSec: Long): Long {
        val slot = floorSlot(nowSec)
        return if (nowSec - slot < 5 * 60) slot - SLOT_SEC else slot
    }

    /** The data range loaded around a window (an hour before, two after). */
    fun loadRange(viewStartSec: Long, spanSec: Long = SPAN_SEC): LongRange =
        (viewStartSec - 60 * 60)..(viewStartSec + spanSec + 2 * 60 * 60)
}

/** What the Live TV group bar filters by. */
sealed class TvLiveFilter {
    abstract val key: String

    data object All : TvLiveFilter() { override val key = "all" }
    data object Favorites : TvLiveFilter() { override val key = "favorites" }
    data object Recents : TvLiveFilter() { override val key = "recents" }
    data class Group(val sourceId: String, val name: String) : TvLiveFilter() {
        override val key = "g:$sourceId:$name"
    }

    companion object {
        fun parse(key: String?): TvLiveFilter = when {
            key == null || key == All.key -> All
            key == Favorites.key -> Favorites
            key == Recents.key -> Recents
            key.startsWith("g:") -> {
                val rest = key.removePrefix("g:")
                val i = rest.indexOf(':')
                if (i <= 0) All else Group(rest.substring(0, i), rest.substring(i + 1))
            }
            else -> All
        }
    }
}

/** One chip of the group bar. [label] null = use the filter's own string (All, Favorites, Recents). */
data class TvLiveGroupChip(val filter: TvLiveFilter, val label: String?, val count: Int? = null)

object TvLiveGroups {
    /**
     * The bar: All, Favorites, Recents, then the groups in order. With
     * several sources a group name repeated across them gets the source's
     * name after it ([sourceNames] by id).
     */
    fun chips(groups: List<IptvGroup>, sourceNames: Map<String, String>): List<TvLiveGroupChip> {
        val repeated = groups.groupBy { it.name }.filterValues { list -> list.map { it.sourceId }.distinct().size > 1 }.keys
        return buildList {
            add(TvLiveGroupChip(TvLiveFilter.All, null))
            add(TvLiveGroupChip(TvLiveFilter.Favorites, null))
            add(TvLiveGroupChip(TvLiveFilter.Recents, null))
            groups.forEach { g ->
                val label = if (g.name in repeated) "${g.name} · ${sourceNames[g.sourceId].orEmpty()}" else g.name
                add(TvLiveGroupChip(TvLiveFilter.Group(g.sourceId, g.id), label, g.count.takeIf { it > 0 }))
            }
        }
    }

    /** [filter] when the bar still has it, else All (a group was hidden, locked or removed). */
    fun valid(filter: TvLiveFilter, chips: List<TvLiveGroupChip>): TvLiveFilter =
        if (chips.any { it.filter == filter }) filter else TvLiveFilter.All
}

/** Moves the item at [index] one place up ([delta] -1) or down (+1); unchanged at the ends. */
fun <T> List<T>.moved(index: Int, delta: Int): List<T> {
    val target = index + delta
    if (index !in indices || target !in indices) return this
    return toMutableList().apply { add(target, removeAt(index)) }
}

/** The refs of rows [first]..[last] (clamped) of [rows], plus [buffer] rows each side. */
fun rowsWindow(rows: List<IptvChannelRef>, first: Int, last: Int, buffer: Int = 4): List<IptvChannelRef> {
    if (rows.isEmpty()) return emptyList()
    val from = (first - buffer).coerceIn(0, rows.lastIndex)
    val to = (last + buffer).coerceIn(from, rows.lastIndex)
    return rows.subList(from, to + 1)
}
