package org.siloserver.silo.common.iptv

/**
 * UTC calendar arithmetic without java.time time zones: guide times and
 * archive addresses are plain epoch seconds and Y-m-d H:M:S fields.
 * Out-of-range days roll over (as Dart's `DateTime.utc` did in Plezilo).
 */
object IptvTime {
    /** Days since 1970-01-01 of a proleptic Gregorian date (month 1..12; day may overflow). */
    fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = if (month <= 2) year - 1 else year
        val era = Math.floorDiv(y, 400)
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + 1 - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era.toLong() * 146097 + doe - 719468 + (day - 1)
    }

    /** Epoch seconds of a UTC date and time. */
    fun epochSeconds(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0, second: Int = 0): Long =
        daysFromCivil(year, month, day) * 86_400L + hour * 3600L + minute * 60L + second

    /** UTC fields of [epochSeconds]: year, month, day, hour, minute, second. */
    fun fields(epochSeconds: Long): IntArray {
        val days = Math.floorDiv(epochSeconds, 86_400L)
        val secs = Math.floorMod(epochSeconds, 86_400L).toInt()
        val z = days + 719468
        val era = Math.floorDiv(z, 146097L)
        val doe = (z - era * 146097).toInt()
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val y = (yoe + era * 400).toInt() + if (m <= 2) 1 else 0
        return intArrayOf(y, m, d, secs / 3600, secs / 60 % 60, secs % 60)
    }

    /**
     * `YYYY-MM-DD hh:mm[:ss]` (also with a `T`) read as UTC, or null. Xtream
     * writes its clock and listings this way.
     */
    fun parseLocalDateTime(text: String?): Long? {
        val t = text?.trim() ?: return null
        val match = LOCAL.matchEntire(t) ?: return null
        val g = match.groupValues
        val month = g[2].toInt()
        val day = g[3].toInt()
        if (month !in 1..12 || day !in 1..31) return null
        return epochSeconds(
            g[1].toInt(), month, day,
            g[4].toInt(), g[5].toInt(), g[6].ifEmpty { "0" }.toInt(),
        )
    }

    private val LOCAL = Regex("""(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})(?::(\d{2}))?(?:\.\d+)?Z?""")

    fun two(v: Int): String = if (v < 10) "0$v" else "$v"
}
