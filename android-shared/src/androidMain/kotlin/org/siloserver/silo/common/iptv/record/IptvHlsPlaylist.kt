package org.siloserver.silo.common.iptv.record

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * What the recorder needs of an HLS playlist (port of Plezilo's
 * `IptvRecorder.parseHlsPlaylist`): a master playlist's best variant (highest
 * BANDWIDTH), or a media playlist's segments, target duration and end.
 * Addresses are resolved against the playlist's own address. Never log them.
 */
data class IptvHlsPlaylist(
    val variant: String?,
    val segments: List<String>,
    val targetDurationSec: Int,
    val ended: Boolean,
) {
    companion object {
        private val BANDWIDTH = Regex("""BANDWIDTH=(\d+)""")

        fun parse(body: String, base: String): IptvHlsPlaylist {
            val baseUrl = base.toHttpUrlOrNull()
            fun resolve(link: String): String? = baseUrl?.resolve(link)?.toString() ?: link.toHttpUrlOrNull()?.toString()
            val lines = body.split('\n').map { it.trim() }
            var variant: String? = null
            var bestBandwidth = -1L
            val segments = ArrayList<String>()
            var targetDuration = 6
            var ended = false
            for (i in lines.indices) {
                val line = lines[i]
                when {
                    line.startsWith("#EXT-X-STREAM-INF") -> {
                        val bw = BANDWIDTH.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                        val next = lines.getOrNull(i + 1).orEmpty()
                        if (next.isNotEmpty() && !next.startsWith("#") && bw > bestBandwidth) {
                            resolve(next)?.let {
                                bestBandwidth = bw
                                variant = it
                            }
                        }
                    }
                    line.startsWith("#EXT-X-TARGETDURATION:") ->
                        targetDuration = line.substringAfter(':').trim().toDoubleOrNull()?.toInt() ?: targetDuration
                    line.startsWith("#EXT-X-ENDLIST") -> ended = true
                    line.isNotEmpty() && !line.startsWith("#") && variant == null -> {
                        // A URI right after #EXT-X-STREAM-INF is a variant, not a segment.
                        val previous = lines.getOrNull(i - 1).orEmpty()
                        if (!previous.startsWith("#EXT-X-STREAM-INF")) resolve(line)?.let(segments::add)
                    }
                }
            }
            return IptvHlsPlaylist(variant, if (variant == null) segments else emptyList(), targetDuration, ended)
        }
    }
}
