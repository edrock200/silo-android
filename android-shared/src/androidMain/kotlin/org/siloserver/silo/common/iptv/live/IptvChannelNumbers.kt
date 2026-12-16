package org.siloserver.silo.common.iptv.live

import org.siloserver.silo.common.iptv.IptvChannel
import org.siloserver.silo.common.iptv.IptvChannelNumbering
import org.siloserver.silo.common.iptv.IptvShownChannel

/**
 * Numbers channels already in display order (port of Plezilo's
 * `numberChannels`): the user's number first; then, with
 * [IptvChannelNumbering.PLAYLIST] (per source), `tvg-chno` / Xtream `num`;
 * every other channel takes the next free number after the highest used.
 * A number already taken is never repeated (the later channel is renumbered).
 */
fun numberChannels(
    channels: List<IptvChannel>,
    numberingOf: (sourceId: String) -> IptvChannelNumbering = { IptvChannelNumbering.PLAYLIST },
): List<IptvShownChannel> {
    val used = HashSet<String>()
    var highest = 0L
    val fixed = arrayOfNulls<String>(channels.size)
    channels.forEachIndexed { i, ch ->
        val explicit = ch.number ?: if (numberingOf(ch.sourceId) == IptvChannelNumbering.PLAYLIST) ch.playlistNumber else null
        val value = explicit?.trim()
        if (value.isNullOrEmpty() || value in used) return@forEachIndexed
        fixed[i] = value
        used += value
        val n = value.toDoubleOrNull()?.let { Math.floor(it).toLong() }
        if (n != null && n > highest) highest = n
    }
    var next = highest + 1
    return channels.mapIndexed { i, ch ->
        val number = fixed[i] ?: run {
            while ("$next" in used) next++
            val value = "$next"
            used += value
            next++
            value
        }
        IptvShownChannel(ch, number)
    }
}
