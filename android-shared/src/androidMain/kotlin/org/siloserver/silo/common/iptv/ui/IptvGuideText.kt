package org.siloserver.silo.common.iptv.ui

import java.text.DateFormat
import java.util.Date
import org.siloserver.silo.common.iptv.IptvProgramme

/** Now/next formatting shared by the TV and phone players, the guide and the mini guide. */
object IptvGuideText {
    /** Local clock time ("21:30" / "9:30 PM") of epoch seconds. */
    fun clock(epochSec: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(epochSec * 1000))

    /** "21:00 – 22:00". */
    fun span(programme: IptvProgramme): String = "${clock(programme.startSec)} – ${clock(programme.stopSec)}"

    /** How far [programme] has run at [nowSec], 0..1. */
    fun progress(programme: IptvProgramme, nowSec: Long = System.currentTimeMillis() / 1000): Float {
        val length = programme.stopSec - programme.startSec
        if (length <= 0) return 0f
        return ((nowSec - programme.startSec).toFloat() / length).coerceIn(0f, 1f)
    }

    /** Minutes left of [programme] at [nowSec] (at least 0). */
    fun minutesLeft(programme: IptvProgramme, nowSec: Long = System.currentTimeMillis() / 1000): Long =
        ((programme.stopSec - nowSec).coerceAtLeast(0) + 59) / 60

    /** "h:mm:ss" / "m:ss" of a duration. */
    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = total / 60 % 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** "S2 E5" from a programme's numbers, else its episode text. */
    fun episodeLabel(programme: IptvProgramme): String? = when {
        programme.season != null && programme.episodeNumber != null -> "S${programme.season} E${programme.episodeNumber}"
        programme.episodeNumber != null -> "E${programme.episodeNumber}"
        else -> programme.episode?.takeIf { it.isNotBlank() }
    }
}
