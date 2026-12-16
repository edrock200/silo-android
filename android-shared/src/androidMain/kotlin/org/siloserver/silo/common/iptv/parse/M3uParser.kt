package org.siloserver.silo.common.iptv.parse

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URLDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * The `#EXTM3U` header: guide addresses and the playlist-wide catch-up
 * defaults each entry may override.
 */
data class M3uHeader(
    /** `url-tvg` / `x-tvg-url` / `tvg-url`, split on commas, in order. */
    val epgUrls: List<String> = emptyList(),
    val catchup: String? = null,
    val catchupSource: String? = null,
    val catchupDays: Int? = null,
    /** Header `tvg-shift`: hours added to every channel's guide. */
    val tvgShift: Double? = null,
    val userAgent: String? = null,
) {
    companion object {
        val EMPTY = M3uHeader()

        fun fromAttributes(attrs: Map<String, String>): M3uHeader {
            val urls = ArrayList<String>()
            for (key in listOf("url-tvg", "x-tvg-url", "tvg-url")) {
                val value = attrs[key] ?: continue
                for (part in value.split(',')) {
                    val url = part.trim()
                    if (url.isNotEmpty() && url !in urls) urls += url
                }
            }
            return M3uHeader(
                epgUrls = urls,
                catchup = nonEmpty(attrs["catchup"] ?: attrs["catchup-type"]),
                catchupSource = nonEmpty(attrs["catchup-source"]),
                catchupDays = attrs["catchup-days"]?.trim()?.toIntOrNull(),
                tvgShift = (attrs["tvg-shift"] ?: attrs["timeshift"])?.trim()?.toDoubleOrNull(),
                userAgent = nonEmpty(attrs["user-agent"] ?: attrs["http-user-agent"]),
            )
        }
    }
}

/** One playlist entry: an `#EXTINF` line, the directives up to its URL, and the URL. */
data class M3uEntry(
    /** The stream URL without its `|Header=value` suffix. */
    val url: String,
    /** The title after the attributes' comma. */
    val title: String,
    /** `#EXTINF` attributes, keys lower-cased. */
    val attributes: Map<String, String> = emptyMap(),
    /** `#EXTGRP` (used when there is no `group-title`). */
    val extGroup: String? = null,
    /** `#EXTVLCOPT`, `#KODIPROP …headers` and the URL suffix (which wins). */
    val headers: Map<String, String> = emptyMap(),
    /** `#EXTINF:<duration>`; -1 (or 0) for a live stream. */
    val duration: Double? = null,
    /** Raw `#KODIPROP:` pairs (diagnostics only). */
    val kodiProps: Map<String, String> = emptyMap(),
) {
    fun attr(key: String): String? = nonEmpty(attributes[key])

    val tvgId: String? get() = attr("tvg-id")
    val tvgName: String? get() = attr("tvg-name")
    val tvgLogo: String? get() = attr("tvg-logo") ?: attr("logo")
    val tvgChno: String? get() = attr("tvg-chno") ?: attr("channel-number") ?: attr("tvg-num") ?: attr("channel-id")
    val group: String? get() = attr("group-title") ?: nonEmpty(extGroup)
    val tvgShift: Double? get() = (attr("tvg-shift") ?: attr("timeshift"))?.toDoubleOrNull()
    val catchup: String? get() = attr("catchup") ?: attr("catchup-type")
    val catchupDays: Int? get() = (attr("catchup-days") ?: attr("tvg-rec"))?.toIntOrNull()
    val catchupSource: String? get() = attr("catchup-source")
    val isRadio: Boolean get() = attr("radio")?.lowercase() == "true"

    /** The title, else `tvg-name`, else the URL's last path segment. */
    val displayName: String
        get() {
            val t = title.trim()
            if (t.isNotEmpty()) return t
            tvgName?.let { return it }
            val path = url.substringBefore('?').substringBefore('#')
            val afterScheme = if (path.contains("://")) path.substringAfter("://").substringAfter('/', "") else path
            val segments = afterScheme.split('/').filter { it.isNotEmpty() }
            return segments.lastOrNull() ?: url
        }
}

internal fun nonEmpty(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }

/**
 * A line-at-a-time M3U / M3U8 parser (port of `m3u_parser.dart`).
 *
 * It holds only the entry being assembled, so a playlist of tens of thousands
 * of entries streams through in constant memory. Tolerates a BOM, CRLF, a
 * missing `#EXTM3U`, unquoted or single-quoted values, commas inside quotes,
 * attributes glued to the duration, `#EXTINF` without a title and blank lines
 * between an `#EXTINF` and its URL.
 */
class M3uStreamParser(private val sink: (M3uEntry) -> Unit) {
    var header: M3uHeader = M3uHeader.EMPTY
        private set
    var entryCount: Int = 0
        private set

    private var first = true
    private var title: String? = null
    private var attrs: Map<String, String> = emptyMap()
    private var duration: Double? = null
    private var extGroup: String? = null
    private var headers = LinkedHashMap<String, String>()
    private var kodi = LinkedHashMap<String, String>()

    fun addLine(raw: String) {
        var line = raw
        if (first) {
            first = false
            if (line.isNotEmpty() && line[0] == '\uFEFF') line = line.substring(1)
        }
        line = line.trim()
        if (line.isEmpty()) return
        if (line.startsWith("#")) directive(line) else emit(line)
    }

    private fun directive(line: String) {
        val upper = (if (line.length >= 16) line.substring(0, 16) else line).uppercase()
        when {
            upper.startsWith("#EXTM3U") -> header = M3uHeader.fromAttributes(parseAttributes(line.substring(7)).first)
            upper.startsWith("#EXTINF") -> {
                reset()
                val body = if (line.length > 8) line.substring(8) else ""
                val parsed = parseExtInf(body)
                duration = parsed.duration
                attrs = parsed.attributes
                title = parsed.title
            }
            upper.startsWith("#EXTGRP:") -> extGroup = line.substring(8).trim()
            upper.startsWith("#EXTVLCOPT:") -> {
                val option = line.substring(11).trim()
                val eq = option.indexOf('=')
                if (eq <= 0) return
                val key = option.substring(0, eq).trim().lowercase()
                val value = option.substring(eq + 1).trim()
                if (value.isEmpty()) return
                when (key) {
                    "http-user-agent" -> headers["User-Agent"] = value
                    "http-referrer", "http-referer" -> headers["Referer"] = value
                    "http-origin" -> headers["Origin"] = value
                }
            }
            upper.startsWith("#KODIPROP:") -> {
                val prop = line.substring(10).trim()
                val eq = prop.indexOf('=')
                if (eq <= 0) return
                val key = prop.substring(0, eq).trim()
                val value = prop.substring(eq + 1).trim()
                kodi[key] = value
                val lower = key.lowercase()
                if (lower.endsWith("stream_headers") || lower.endsWith("manifest_headers")) {
                    headers.putAll(parseHeaderPairs(value))
                }
            }
            // Other directives (#EXTALB, #EXT-X-*, comments) are ignored.
        }
    }

    private fun emit(line: String) {
        val (url, suffix) = splitUrlHeaders(line)
        val merged = LinkedHashMap(headers).apply { putAll(suffix) }
        entryCount++
        sink(
            M3uEntry(
                url = url,
                title = title.orEmpty(),
                attributes = attrs,
                extGroup = extGroup,
                headers = merged,
                duration = duration,
                kodiProps = kodi,
            ),
        )
        reset()
    }

    private fun reset() {
        title = null
        attrs = emptyMap()
        duration = null
        extGroup = null
        headers = LinkedHashMap()
        kodi = LinkedHashMap()
    }

    data class ExtInf(val duration: Double?, val attributes: Map<String, String>, val title: String)

    companion object {
        /** Parse a whole playlist; returns the header. */
        fun parse(input: InputStream, sink: (M3uEntry) -> Unit): M3uHeader {
            val parser = M3uStreamParser(sink)
            readerOf(input).useLines { lines -> lines.forEach(parser::addLine) }
            return parser.header
        }

        /** UTF-8 lines of [input], malformed bytes replaced. */
        fun readerOf(input: InputStream): BufferedReader {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
            return BufferedReader(InputStreamReader(input, decoder), 64 * 1024)
        }

        /** `#EXTINF:` body: `<duration> key="v" key2=v2,Title`. */
        fun parseExtInf(body: String): ExtInf {
            var i = 0
            while (i < body.length && body[i] == ' ') i++
            val durStart = i
            while (i < body.length) {
                val c = body[i]
                if (c == ' ' || c == ',' || c == '\t') break
                // `-1tvg-id="x"`: attributes glued to the duration.
                if (!(c == '-' || c == '.' || c in '0'..'9')) break
                i++
            }
            val duration = body.substring(durStart, i).toDoubleOrNull()
            val (attributes, rest) = parseAttributes(body.substring(i))
            return ExtInf(duration, attributes, rest.trim())
        }

        /**
         * `key=value` pairs until an unquoted comma; the text after it is the
         * rest. Keys lower-cased; values double-, single- or unquoted.
         */
        fun parseAttributes(text: String): Pair<Map<String, String>, String> {
            val attrs = LinkedHashMap<String, String>()
            var i = 0
            val n = text.length
            while (i < n) {
                while (i < n && (text[i] == ' ' || text[i] == '\t')) i++
                if (i >= n) break
                if (text[i] == ',') return attrs to text.substring(i + 1)
                val keyStart = i
                while (i < n) {
                    val c = text[i]
                    if (c == '=' || c == ' ' || c == ',' || c == '\t') break
                    i++
                }
                val key = text.substring(keyStart, i).lowercase()
                if (i >= n || text[i] != '=') {
                    // A bare word: a following comma still separates the title.
                    if (i < n && text[i] == ',') return attrs to text.substring(i + 1)
                    continue
                }
                i++ // '='
                val value: String
                if (i < n && (text[i] == '"' || text[i] == '\'')) {
                    val quote = text[i]
                    i++
                    val valueStart = i
                    while (i < n && text[i] != quote) i++
                    value = text.substring(valueStart, i)
                    if (i < n) i++
                } else {
                    val valueStart = i
                    while (i < n) {
                        val c = text[i]
                        if (c == ' ' || c == ',' || c == '\t') break
                        i++
                    }
                    value = text.substring(valueStart, i)
                }
                if (key.isNotEmpty()) attrs[key] = value.trim()
            }
            return attrs to ""
        }

        /** `http://x/y.ts|User-Agent=Foo&Referer=http://z` → the URL and headers. */
        fun splitUrlHeaders(line: String): Pair<String, Map<String, String>> {
            val bar = line.indexOf('|')
            if (bar < 0) return line to emptyMap()
            return line.substring(0, bar).trim() to parseHeaderPairs(line.substring(bar + 1))
        }

        /** `User-Agent=Foo&Referer=http%3A%2F%2Fz` (values may be URL-encoded). */
        fun parseHeaderPairs(text: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (pair in text.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val rawKey = pair.substring(0, eq).trim()
                var value = pair.substring(eq + 1).trim()
                if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length - 1)
                }
                value = try {
                    // Keep '+' literal (Dart's decodeComponent does not turn it into a space).
                    URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
                } catch (_: IllegalArgumentException) {
                    value
                }
                if (value.isEmpty()) continue
                out[canonicalHeaderName(rawKey)] = value
            }
            return out
        }

        fun canonicalHeaderName(raw: String): String = when (raw.lowercase()) {
            "user-agent", "useragent", "http-user-agent" -> "User-Agent"
            "referer", "referrer", "http-referrer", "http-referer" -> "Referer"
            "origin", "http-origin" -> "Origin"
            "cookie" -> "Cookie"
            else -> raw
        }
    }
}
