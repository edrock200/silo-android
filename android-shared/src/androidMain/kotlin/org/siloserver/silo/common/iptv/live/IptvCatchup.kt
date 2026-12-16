package org.siloserver.silo.common.iptv.live

import java.net.URLEncoder
import org.siloserver.silo.common.iptv.IptvTime

/**
 * Catch-up modes (port of Plezilo's `iptv_catchup.dart`):
 *
 * - `default`: the source is a whole URL template.
 * - `append`: the source is appended to the channel URL.
 * - `shift` / `timeshift`: `utc={utc}&lutc={lutc}` is appended.
 * - `flussonic` (`flussonic-hls`, `flussonic-ts`, `fs`): the last path element
 *   becomes `timeshift_abs-{utc}.ts` or `<stem>-{utc}-{duration}.m3u8`.
 * - `xc`: an Xtream-style URL becomes the `/timeshift/` route.
 */
enum class IptvCatchupMode(val id: String) {
    NONE(""), DEFAULT("default"), APPEND("append"), SHIFT("shift"), FLUSSONIC("flussonic"), XTREAM("xc");

    companion object {
        fun parse(raw: String?): IptvCatchupMode = when (raw?.trim()?.lowercase().orEmpty()) {
            "default" -> DEFAULT
            "append" -> APPEND
            "shift", "timeshift" -> SHIFT
            "flussonic", "flussonic-hls", "flussonic-ts", "fs" -> FLUSSONIC
            "xc" -> XTREAM
            else -> NONE
        }
    }
}

/**
 * Archive address building. Times are epoch seconds; durations seconds.
 *
 * Template placeholders (UTC): `{utc}` / `${start}` / `{start}` start,
 * `{utcend}` / `${end}` / `{end}` end, `{lutc}` / `{now}` / `{timestamp}` now,
 * `{duration}`, `{duration:60}` (divided), `{offset}` / `{offset:60}` seconds
 * from start to now, `{Y}{m}{d}{H}{M}{S}` start parts, `{utc:YmdHMS}` /
 * `${start:YmdHMS}` / `{(b)YmdHMS}` formatted start, `{(e)YmdHMS}` formatted
 * end, `{catchup-id}`.
 */
object IptvCatchup {
    /** The archive URL for [channelUrl] from [startSec] for [durationSec], or null. */
    fun build(
        mode: IptvCatchupMode,
        channelUrl: String,
        source: String?,
        startSec: Long,
        durationSec: Long,
        nowSec: Long,
        catchupId: String? = null,
    ): String? = when (mode) {
        IptvCatchupMode.NONE -> null
        IptvCatchupMode.DEFAULT -> {
            if (source.isNullOrBlank()) {
                null
            } else {
                val template = if (source.contains("://")) source else appendQuery(channelUrl, source)
                fill(template, startSec, durationSec, nowSec, catchupId)
            }
        }
        IptvCatchupMode.APPEND ->
            if (source.isNullOrBlank()) {
                fill(appendQuery(channelUrl, "utc={utc}&lutc={lutc}"), startSec, durationSec, nowSec)
            } else {
                fill("$channelUrl$source", startSec, durationSec, nowSec, catchupId)
            }
        IptvCatchupMode.SHIFT -> fill(appendQuery(channelUrl, "utc={utc}&lutc={lutc}"), startSec, durationSec, nowSec)
        IptvCatchupMode.FLUSSONIC -> flussonic(channelUrl, startSec, durationSec)
        IptvCatchupMode.XTREAM -> xtreamFromChannelUrl(channelUrl, startSec, durationSec)
    }

    private fun appendQuery(url: String, query: String): String {
        val q = if (query.startsWith("?") || query.startsWith("&")) query.substring(1) else query
        return if (url.contains('?')) "$url&$q" else "$url?$q"
    }

    /** scheme://authority, path, and the `?query#fragment` tail of [url]. */
    private data class Parts(val head: String, val path: String, val tail: String)

    private fun split(url: String): Parts? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return null
        val afterAuthority = url.indexOfAny(charArrayOf('/', '?', '#'), schemeEnd + 3).let { if (it < 0) url.length else it }
        val head = url.substring(0, afterAuthority)
        val rest = url.substring(afterAuthority)
        val tailAt = rest.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) rest.length else it }
        return Parts(head, rest.substring(0, tailAt), rest.substring(tailAt))
    }

    private fun flussonic(channelUrl: String, startSec: Long, durationSec: Long): String {
        val parts = split(channelUrl) ?: return channelUrl
        val segments = parts.path.split('/').filter { it.isNotEmpty() }.toMutableList()
        if (segments.isEmpty()) return channelUrl
        val last = segments.removeAt(segments.lastIndex)
        val replacement = when {
            last.endsWith(".m3u8") -> "${last.dropLast(5)}-$startSec-$durationSec.m3u8"
            last == "mpegts" || last.endsWith(".ts") -> "timeshift_abs-$startSec.ts"
            else -> {
                segments += last
                "timeshift_abs-$startSec.ts"
            }
        }
        segments += replacement
        return parts.head + "/" + segments.joinToString("/") + parts.tail
    }

    /**
     * `http://host[:port]/[live/]{user}/{pass}/{id}[.ext]` →
     * `http://host[:port]/timeshift/{user}/{pass}/{minutes}/{Y-m-d:H-M}/{id}.ts`.
     */
    fun xtreamFromChannelUrl(channelUrl: String, startSec: Long, durationSec: Long): String? {
        val parts = split(channelUrl) ?: return null
        val segments = parts.path.split('/').filter { it.isNotEmpty() }.toMutableList()
        if (segments.firstOrNull() == "live") segments.removeAt(0)
        if (segments.size < 3) return null
        val idPart = segments[segments.size - 1]
        val pass = segments[segments.size - 2]
        val user = segments[segments.size - 3]
        val id = idPart.substringBefore('.')
        val prefix = segments.subList(0, segments.size - 3)
        val head = if (prefix.isEmpty()) parts.head else parts.head + "/" + prefix.joinToString("/")
        // The path parts are already escaped: rebuild without escaping again.
        return timeshiftUrl(head, user, pass, id, startSec, durationSec, escaped = true)
    }

    /**
     * Xtream's archive route. The start is written in the server's clock
     * ([serverOffsetSec] from UTC).
     */
    fun xtreamTimeshiftUrl(
        base: String,
        username: String,
        password: String,
        streamId: String,
        startSec: Long,
        durationSec: Long,
        serverOffsetSec: Long = 0,
        phpRoute: Boolean = false,
    ): String = timeshiftUrl(base, username, password, streamId, startSec, durationSec, serverOffsetSec, phpRoute)

    private fun timeshiftUrl(
        base: String,
        username: String,
        password: String,
        streamId: String,
        startSec: Long,
        durationSec: Long,
        serverOffsetSec: Long = 0,
        phpRoute: Boolean = false,
        escaped: Boolean = false,
    ): String {
        val minutes = ((durationSec + 59) / 60).coerceIn(1, 24 * 60)
        val f = IptvTime.fields(startSec + serverOffsetSec)
        val stamp = "${f[0]}-${IptvTime.two(f[1])}-${IptvTime.two(f[2])}:${IptvTime.two(f[3])}-${IptvTime.two(f[4])}"
        val u = if (escaped) username else encodeComponent(username)
        val p = if (escaped) password else encodeComponent(password)
        return if (phpRoute) {
            "$base/streaming/timeshift.php?username=$u&password=$p&stream=$streamId&start=$stamp&duration=$minutes"
        } else {
            "$base/timeshift/$u/$p/$minutes/$stamp/$streamId.ts"
        }
    }

    private val PLACEHOLDER = Regex("""\$?\{([^}]*)\}""")

    /** Replace every placeholder of [template]. */
    fun fill(template: String, startSec: Long, durationSec: Long, nowSec: Long, catchupId: String? = null): String {
        val endSec = startSec + durationSec
        val offset = nowSec - startSec
        return PLACEHOLDER.replace(template) { m ->
            val raw = m.groupValues[1]
            val colon = raw.indexOf(':')
            val name = (if (colon < 0) raw else raw.substring(0, colon)).trim()
            val arg = if (colon < 0) null else raw.substring(colon + 1)
            fun divided(value: Long): Long {
                val d = arg?.toLongOrNull()
                return if (d == null || d <= 0) value else value / d
            }
            fun timeOr(epoch: Long): String =
                if (arg != null && arg.toLongOrNull() == null) format(epoch, arg) else "$epoch"
            val start = IptvTime.fields(startSec)
            when (name) {
                "utc", "start", "timestamp_start" -> timeOr(startSec)
                "utcend", "end" -> timeOr(endSec)
                "lutc", "now", "timestamp" -> timeOr(nowSec)
                "duration" -> "${divided(durationSec)}"
                "offset" -> "${divided(offset)}"
                "catchup-id" -> catchupId.orEmpty()
                "Y" -> "${start[0]}"
                "m" -> IptvTime.two(start[1])
                "d" -> IptvTime.two(start[2])
                "H" -> IptvTime.two(start[3])
                "M" -> IptvTime.two(start[4])
                "S" -> IptvTime.two(start[5])
                "(b)YmdHMS", "(b)" -> format(startSec, arg ?: "YmdHMS")
                "(e)YmdHMS", "(e)" -> format(endSec, arg ?: "YmdHMS")
                else -> when {
                    name.startsWith("(b)") -> format(startSec, name.substring(3))
                    name.startsWith("(e)") -> format(endSec, name.substring(3))
                    else -> m.value
                }
            }
        }
    }

    /** Format with the letters Y m d H M S (anything else is copied). */
    fun format(epochSec: Long, pattern: String): String {
        val f = IptvTime.fields(epochSec)
        val out = StringBuilder()
        for (ch in pattern) {
            when (ch) {
                'Y' -> out.append(f[0])
                'm' -> out.append(IptvTime.two(f[1]))
                'd' -> out.append(IptvTime.two(f[2]))
                'H' -> out.append(IptvTime.two(f[3]))
                'M' -> out.append(IptvTime.two(f[4]))
                'S' -> out.append(IptvTime.two(f[5]))
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    /** Dart's `Uri.encodeComponent`: everything but `A-Za-z0-9-_.!~*'()` is %-escaped. */
    fun encodeComponent(value: String): String =
        URLEncoder.encode(value, "UTF-8")
            .replace("+", "%20")
            .replace("%21", "!")
            .replace("%27", "'")
            .replace("%28", "(")
            .replace("%29", ")")
            .replace("%7E", "~")
}
