package org.siloserver.silo.common.iptv.parse

import java.text.Normalizer

/** How a channel's guide was found. */
enum class IptvEpgMatch { MANUAL, TVG_ID, NAME, NONE }

/**
 * Matches playlist channels to XMLTV channels (port of `iptv_epg_matching.dart`).
 *
 * Order: the user's choice, then `tvg-id` (exact, then case-insensitive), then
 * the normalised display name (`tvg-name`, then the title) against every
 * `<display-name>` of the guide.
 */
class IptvEpgMatcher(guideIds: Iterable<String>, guideNames: Map<String, String>) {
    private val ids = HashMap<String, String>()
    private val lowerIds = HashMap<String, String>()

    /** Normalised display name → guide channel id. */
    private val names = HashMap<String, String>(guideNames)

    init {
        for (id in guideIds) {
            ids[id] = id
            lowerIds.putIfAbsent(id.lowercase(), id)
        }
    }

    fun match(manual: String? = null, tvgId: String? = null, tvgName: String? = null, title: String? = null): Pair<String?, IptvEpgMatch> {
        if (!manual.isNullOrEmpty()) return manual to IptvEpgMatch.MANUAL
        if (!tvgId.isNullOrEmpty()) {
            val exact = ids[tvgId] ?: lowerIds[tvgId.lowercase()]
            if (exact != null) return exact to IptvEpgMatch.TVG_ID
        }
        for (name in listOf(tvgName, title)) {
            if (name.isNullOrEmpty()) continue
            val key = normaliseChannelName(name)
            if (key.isEmpty()) continue
            val id = names[key]
            if (id != null) return id to IptvEpgMatch.NAME
        }
        return null to IptvEpgMatch.NONE
    }
}

private val BRACKETED = Regex("""[\[(][^\])]*[\])]""")
private val QUALITY = Regex(
    """\b(uhd|fhd|hd|sd|hevc|h265|h264|4k|8k|1080p?|720p?|576p?|480p?|50fps|60fps|backup|raw|vip|multi)\b""",
)
private val COUNTRY_PREFIX = Regex("""^([a-z]{2,3})\s*[:|]\s*""")
private val NON_ALNUM = Regex("""[^a-z0-9]+""")
private val MARKS = Regex("[\\u0300-\\u036f]")

/**
 * A channel name reduced to what identifies it: accents folded, lower case,
 * bracketed notes, quality tags and a leading `UK:` / `US |` prefix removed,
 * punctuation and spaces dropped. `"BBC One HD"`, `"UK: BBC ONE (1080p)"` and
 * `"bbc.one"` all become `bbcone`.
 */
fun normaliseChannelName(name: String): String {
    var s = MARKS.replace(Normalizer.normalize(name, Normalizer.Form.NFKD), "").lowercase().trim()
    s = BRACKETED.replace(s, " ")
    s = COUNTRY_PREFIX.replaceFirst(s, "")
    s = QUALITY.replace(s, " ")
    s = s.replace("&", "and").replace("+", "plus")
    return NON_ALNUM.replace(s, "")
}
