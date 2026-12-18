package org.siloserver.silo.android.ui.screens.livetv

import java.util.Calendar
import java.util.TimeZone
import org.siloserver.silo.common.iptv.IptvChannelRef
import org.siloserver.silo.common.iptv.IptvGroup
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvShownChannel

// Pure models of the Live TV tab (unit-tested): the guide's time maths and the
// group bar.

/** One box of a guide row: a programme, or a gap without guide data. */
internal data class GuideCell(
    val startSec: Long,
    val stopSec: Long,
    val programme: IptvProgramme?,
)

internal object GuideLayout {
    const val SLOT_SEC = 30L * 60

    /** Local midnight of the day [dayOffset] days from the day of [nowSec]. */
    fun dayStartSec(nowSec: Long, dayOffset: Int, zone: TimeZone = TimeZone.getDefault()): Long {
        val cal = Calendar.getInstance(zone)
        cal.timeInMillis = nowSec * 1000
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        cal.add(Calendar.DAY_OF_YEAR, dayOffset)
        return cal.timeInMillis / 1000
    }

    /** The guide window of a day: local midnight to the next (23 or 25 h on DST days). */
    fun dayWindow(nowSec: Long, dayOffset: Int, zone: TimeZone = TimeZone.getDefault()): LongRange {
        val start = dayStartSec(nowSec, dayOffset, zone)
        val end = dayStartSec(nowSec, dayOffset + 1, zone)
        return start until end
    }

    /** Slot starts (every 30 min) of `[startSec, endSec)`. */
    fun slots(startSec: Long, endSec: Long): List<Long> {
        val first = startSec - Math.floorMod(startSec, SLOT_SEC) + if (Math.floorMod(startSec, SLOT_SEC) == 0L) 0 else SLOT_SEC
        val out = ArrayList<Long>()
        var t = first
        while (t < endSec) {
            out += t
            t += SLOT_SEC
        }
        return out
    }

    /**
     * Cells of a row inside `[startSec, endSec)`: programmes clipped to the
     * window, overlaps trimmed (a programme starting before the previous one
     * ended starts where it ended), gaps filled with empty cells. Sorted.
     */
    fun cells(programmes: List<IptvProgramme>, startSec: Long, endSec: Long): List<GuideCell> {
        if (endSec <= startSec) return emptyList()
        val out = ArrayList<GuideCell>()
        var cursor = startSec
        for (p in programmes.sortedBy { it.startSec }) {
            val s = maxOf(p.startSec, cursor)
            val e = minOf(p.stopSec, endSec)
            if (e <= s) continue
            if (s > cursor) out += GuideCell(cursor, s, null)
            out += GuideCell(s, e, p)
            cursor = e
            if (cursor >= endSec) break
        }
        if (cursor < endSec) out += GuideCell(cursor, endSec, null)
        return out
    }

    /** Index range of [cells] overlapping `[fromSec, toSec)` (empty when none). */
    fun visible(cells: List<GuideCell>, fromSec: Long, toSec: Long): List<GuideCell> =
        cells.filter { it.stopSec > fromSec && it.startSec < toSec }

    /** Where to scroll to show [nowSec] a little after the left edge (an hour's quarter). */
    fun nowScrollSec(nowSec: Long, startSec: Long, endSec: Long): Long =
        (nowSec - SLOT_SEC / 2).coerceIn(startSec, maxOf(startSec, endSec - SLOT_SEC))

    /** Which of the guide's days ([-past, +future]) holds [nowSec] relative to the selected one. */
    fun dayOffsets(pastDays: Int, futureDays: Int): List<Int> = (-pastDays.coerceIn(0, 14)..futureDays.coerceIn(0, 14)).toList()
}

/** A choice of the group bar. */
internal sealed class GroupFilter {
    abstract val key: String

    data object All : GroupFilter() {
        override val key = "all"
    }

    data object Favorites : GroupFilter() {
        override val key = "fav"
    }

    data object Recents : GroupFilter() {
        override val key = "recent"
    }

    data class Group(val sourceId: String, val name: String) : GroupFilter() {
        override val key = "g:$sourceId:$name"
    }
}

internal data class GroupBarEntry(val filter: GroupFilter, val label: String, val locked: Boolean = false)

internal object GroupBarModel {
    /**
     * Groups as bar entries after All/Favorites/Recents (labels for those come
     * from the UI). A group name used by several sources gets the source name.
     */
    fun groupEntries(groups: List<IptvGroup>, sourceNames: Map<String, String>): List<GroupBarEntry> {
        val countByName = groups.groupingBy { it.name }.eachCount()
        return groups.map { g ->
            val label = if ((countByName[g.name] ?: 0) > 1) "${g.name} · ${sourceNames[g.sourceId] ?: ""}".trimEnd(' ', '·') else g.name
            GroupBarEntry(GroupFilter.Group(g.sourceId, g.name), label, g.locked)
        }
    }

    /** Finds a filter by key among [entries] (fixed ones always resolve); falls back to All. */
    fun resolve(key: String?, entries: List<GroupBarEntry>): GroupFilter = when (key) {
        null, GroupFilter.All.key -> GroupFilter.All
        GroupFilter.Favorites.key -> GroupFilter.Favorites
        GroupFilter.Recents.key -> GroupFilter.Recents
        else -> entries.firstOrNull { it.filter.key == key }?.filter ?: GroupFilter.All
    }

    /**
     * The channels a filter shows: All = [all]; Favorites / Recents = those
     * lists (already ordered); a group = its channels in [all]'s order.
     */
    fun apply(
        filter: GroupFilter,
        all: List<IptvShownChannel>,
        favorites: List<IptvShownChannel>,
        recents: List<IptvShownChannel>,
    ): List<IptvShownChannel> = when (filter) {
        GroupFilter.All -> all
        GroupFilter.Favorites -> favorites
        GroupFilter.Recents -> recents
        is GroupFilter.Group -> all.filter { it.channel.sourceId == filter.sourceId && it.channel.group == filter.name }
    }

    /** [list] with [ref] moved one place up (-1) or down (+1); unchanged at an edge. */
    fun <T> move(list: List<T>, index: Int, delta: Int): List<T> {
        val target = index + delta
        if (index !in list.indices || target !in list.indices) return list
        val out = list.toMutableList()
        val item = out.removeAt(index)
        out.add(target, item)
        return out
    }

    fun refsOf(list: List<IptvShownChannel>): List<IptvChannelRef> = list.map { it.ref }
}
