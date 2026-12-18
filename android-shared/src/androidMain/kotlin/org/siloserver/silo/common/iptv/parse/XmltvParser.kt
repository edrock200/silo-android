package org.siloserver.silo.common.iptv.parse

import android.util.Xml
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream
import org.siloserver.silo.common.iptv.IptvTime
import org.xmlpull.v1.XmlPullParser

/** A `<channel>` of an XMLTV guide. */
data class XmltvChannel(val id: String, val displayNames: List<String> = emptyList(), val icon: String? = null)

/** A `<programme>` of an XMLTV guide. Times are epoch seconds (UTC). */
data class XmltvProgramme(
    val channel: String,
    val start: Long,
    val stop: Long,
    val title: String,
    val subTitle: String? = null,
    val description: String? = null,
    val category: String? = null,
    val icon: String? = null,
    /** `episode-num` `onscreen`, or a label built from `xmltv_ns`. */
    val episode: String? = null,
    val season: Int? = null,
    val episodeNumber: Int? = null,
    val rating: String? = null,
    val year: Int? = null,
    val isNew: Boolean = false,
)

/**
 * Streaming XMLTV reader (port of `xmltv_parser.dart`) on Android's
 * [XmlPullParser]: a guide of hundreds of megabytes passes through in the
 * memory of one programme. Gzip is recognised by its magic bytes, whatever the
 * address or content type says; malformed UTF-8 is replaced.
 */
class XmltvStreamParser(
    private val onChannel: (XmltvChannel) -> Unit,
    private val onProgramme: (XmltvProgramme) -> Unit,
    /** Early filter on (channel, start, stop): refused programmes are skipped before their children are read. */
    private val keepProgramme: ((channel: String, start: Long, stop: Long) -> Boolean)? = null,
) {
    var channels = 0
        private set
    var programmes = 0
        private set
    var skipped = 0
        private set

    private enum class Section { CHANNEL, PROGRAMME }

    private var section: Section? = null
    private var field: String? = null
    private val text = StringBuilder()
    private var skipCurrent = false

    private var chId: String? = null
    private val chNames = ArrayList<String>()
    private var chIcon: String? = null

    private var pChannel: String? = null
    private var pStart: Long? = null
    private var pStop: Long? = null
    private var pTitle: String? = null
    private var pSub: String? = null
    private var pDesc: String? = null
    private var pCategory: String? = null
    private var pIcon: String? = null
    private var pEpisodeOnscreen: String? = null
    private var pEpisodeNs: String? = null
    private var pEpisodeSystem: String? = null
    private var pRating: String? = null
    private var pYear: String? = null
    private var pNew = false
    private var inRating = false

    /** Parse a plain or gzip byte stream to its end. */
    fun parse(input: InputStream) {
        val stream = decodeStream(input) ?: return
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        // KXml's relaxed mode keeps undefined entities (&nbsp; in real guides) instead of failing.
        runCatching { parser.setFeature(RELAXED, true) }
        parser.setInput(InputStreamReader(stream, decoder))
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> start(local(parser.name), parser)
                XmlPullParser.END_TAG -> end(local(parser.name))
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (field != null && !skipCurrent) text.append(parser.text)
            }
            event = parser.next()
        }
    }

    private fun local(name: String?): String {
        val n = name.orEmpty()
        val colon = n.indexOf(':')
        return if (colon < 0) n else n.substring(colon + 1)
    }

    private fun attr(parser: XmlPullParser, name: String): String? {
        for (i in 0 until parser.attributeCount) {
            if (local(parser.getAttributeName(i)) == name) return parser.getAttributeValue(i)
        }
        return null
    }

    private fun start(name: String, parser: XmlPullParser) {
        val current = section
        if (current == null) {
            if (name == "channel") {
                section = Section.CHANNEL
                chId = attr(parser, "id")
                chNames.clear()
                chIcon = null
            } else if (name == "programme") {
                section = Section.PROGRAMME
                pChannel = attr(parser, "channel")
                pStart = parseXmltvTime(attr(parser, "start"))
                pStop = parseXmltvTime(attr(parser, "stop"))
                pTitle = null; pSub = null; pDesc = null; pCategory = null; pIcon = null
                pEpisodeOnscreen = null; pEpisodeNs = null; pEpisodeSystem = null; pRating = null; pYear = null
                inRating = false
                pNew = false
                val channel = pChannel
                val s = pStart
                skipCurrent = channel == null || s == null ||
                    (keepProgramme != null && !keepProgramme.invoke(channel, s, pStop ?: (s + 3600)))
            }
            return
        }
        if (skipCurrent) return
        if (current == Section.CHANNEL) {
            if (name == "display-name") beginField(name)
            else if (name == "icon" && chIcon == null) chIcon = attr(parser, "src")
            return
        }
        when (name) {
            "title", "sub-title", "desc", "category", "date" -> beginField(name)
            "episode-num" -> {
                pEpisodeSystem = attr(parser, "system")
                beginField(name)
            }
            "icon" -> if (pIcon == null) pIcon = attr(parser, "src")
            "rating" -> inRating = true
            "new" -> pNew = true
            "value" -> if (inRating) beginField("rating-value")
        }
    }

    private fun beginField(name: String) {
        field = name
        text.setLength(0)
    }

    private fun end(name: String) {
        when (section) {
            Section.CHANNEL -> {
                if (name == "display-name" && field == "display-name") {
                    val value = text.toString().trim()
                    if (value.isNotEmpty()) chNames += value
                    field = null
                } else if (name == "channel") {
                    val id = chId?.trim()
                    if (!id.isNullOrEmpty()) {
                        channels++
                        onChannel(XmltvChannel(id, chNames.toList(), chIcon))
                    }
                    section = null
                    field = null
                }
                return
            }
            Section.PROGRAMME -> Unit
            null -> return
        }
        if (name == "programme") {
            finishProgramme()
            section = null
            field = null
            skipCurrent = false
            return
        }
        if (skipCurrent) return
        if (name == "rating") inRating = false
        val f = field ?: return
        val matches = f == name || (f == "rating-value" && name == "value")
        if (!matches) return
        val value = text.toString().trim()
        field = null
        if (value.isEmpty()) return
        when (f) {
            "title" -> if (pTitle == null) pTitle = value
            "sub-title" -> if (pSub == null) pSub = value
            "desc" -> if (pDesc == null) pDesc = value
            "category" -> if (pCategory == null) pCategory = value
            "date" -> if (pYear == null) pYear = value
            "episode-num" -> when (pEpisodeSystem) {
                "xmltv_ns" -> if (pEpisodeNs == null) pEpisodeNs = value
                "onscreen", null -> if (pEpisodeOnscreen == null) pEpisodeOnscreen = value
            }
            "rating-value" -> if (pRating == null) pRating = value
        }
    }

    private fun finishProgramme() {
        if (skipCurrent) {
            skipped++
            return
        }
        val channel = pChannel?.trim()
        val s = pStart
        if (channel.isNullOrEmpty() || s == null) {
            skipped++
            return
        }
        // A programme without a stop runs an hour.
        val stop = pStop?.takeIf { it > s } ?: (s + 3600)
        val ns = parseXmltvNs(pEpisodeNs)
        programmes++
        onProgramme(
            XmltvProgramme(
                channel = channel,
                start = s,
                stop = stop,
                title = pTitle.orEmpty(),
                subTitle = pSub,
                description = pDesc,
                category = pCategory,
                icon = pIcon,
                episode = pEpisodeOnscreen ?: ns.label,
                season = ns.season,
                episodeNumber = ns.episode,
                rating = pRating,
                year = pYear?.takeIf { it.length >= 4 }?.substring(0, 4)?.toIntOrNull(),
                isNew = pNew,
            ),
        )
    }

    companion object {
        private const val RELAXED = "http://xmlpull.org/v1/doc/features.html#relaxed"

        /** The plain bytes of a plain or gzip stream (by magic bytes); null when empty. */
        fun decodeStream(input: InputStream): InputStream? {
            val buffered = BufferedInputStream(input, 64 * 1024)
            buffered.mark(4)
            val b0 = buffered.read()
            if (b0 < 0) return null
            val b1 = buffered.read()
            buffered.reset()
            return if (b0 == 0x1f && b1 == 0x8b) BufferedInputStream(GZIPInputStream(buffered, 64 * 1024), 64 * 1024) else buffered
        }
    }
}

data class XmltvEpisodeNumber(val season: Int?, val episode: Int?, val label: String?)

/**
 * XMLTV time: `YYYYMMDDhhmmss ±hhmm` (seconds, minutes and zone optional; no
 * zone means UTC; `+02:00` accepted). Epoch seconds, or null.
 */
fun parseXmltvTime(raw: String?): Long? {
    val text = raw?.trim() ?: return null
    if (text.length < 8) return null
    var i = 0
    while (i < text.length && text[i] in '0'..'9') i++
    val digits = text.substring(0, i)
    if (digits.length < 8) return null
    fun part(from: Int, len: Int): Int = if (digits.length >= from + len) digits.substring(from, from + len).toInt() else 0
    val year = part(0, 4)
    val month = part(4, 2)
    val day = part(6, 2)
    if (month !in 1..12 || day !in 1..31) return null
    var offsetMinutes = 0
    val rest = text.substring(i).trim()
    if (rest.isNotEmpty()) {
        val sign = when (rest[0]) { '-' -> -1; '+' -> 1; else -> 0 }
        val body = if (sign == 0) "" else rest.substring(1).replace(":", "")
        if (sign != 0 && body.length >= 2 && body.all { it in '0'..'9' }) {
            val hh = body.substring(0, 2).toInt()
            val mm = if (body.length >= 4) body.substring(2, 4).toInt() else 0
            offsetMinutes = sign * (hh * 60 + mm)
        }
    }
    return IptvTime.epochSeconds(year, month, day, part(8, 2), part(10, 2), part(12, 2)) - offsetMinutes * 60L
}

/** `xmltv_ns` is zero-based `season.episode.part` (each `n/total`); returns one-based numbers and `S01E02`. */
fun parseXmltvNs(raw: String?): XmltvEpisodeNumber {
    if (raw == null) return XmltvEpisodeNumber(null, null, null)
    val parts = raw.split('.')
    fun read(index: Int): Int? = parts.getOrNull(index)?.split('/')?.first()?.trim()?.toIntOrNull()?.plus(1)
    val season = read(0)
    val episode = read(1)
    if (season == null && episode == null) return XmltvEpisodeNumber(null, null, null)
    val label = buildString {
        if (season != null) append("S").append(season.toString().padStart(2, '0'))
        if (episode != null) append("E").append(episode.toString().padStart(2, '0'))
    }
    return XmltvEpisodeNumber(season, episode, label)
}
