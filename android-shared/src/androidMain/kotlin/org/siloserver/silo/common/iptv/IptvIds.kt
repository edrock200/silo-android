package org.siloserver.silo.common.iptv

/**
 * Item ids of an IPTV source (ported from Plezilo's `iptv_ids.dart`). None
 * holds a login or a stream address.
 *
 * - `m<stream_id>`: a movie (Xtream stream id, or an M3U movie row id).
 * - `s<series_id>`: a series; `s<series_id>.<season>`: one of its seasons.
 * - `e<series_id>.<episode_id>`: an episode.
 * - `c<channel_id>`: a live channel.
 * - `r<recording_id>`: a local recording.
 */
sealed class IptvItemId {
    data class Movie(val streamId: String) : IptvItemId() {
        override fun toString() = "m$streamId"
    }

    data class Series(val seriesId: String) : IptvItemId() {
        override fun toString() = "s$seriesId"
    }

    data class Season(val seriesId: String, val season: Int) : IptvItemId() {
        override fun toString() = "s$seriesId.$season"
    }

    data class Episode(val seriesId: String, val episodeId: String) : IptvItemId() {
        override fun toString() = "e$seriesId.$episodeId"
    }

    data class Channel(val channelId: String) : IptvItemId() {
        override fun toString() = "c$channelId"
    }

    data class Recording(val recordingId: String) : IptvItemId() {
        override fun toString() = "r$recordingId"
    }

    companion object {
        fun parse(id: String): IptvItemId? {
            if (id.length < 2) return null
            val body = id.substring(1)
            return when (id[0]) {
                'm' -> Movie(body)
                's' -> {
                    val dot = body.lastIndexOf('.')
                    val season = if (dot > 0) body.substring(dot + 1).toIntOrNull() else null
                    if (season != null) Season(body.substring(0, dot), season) else Series(body)
                }
                'e' -> {
                    val dot = body.indexOf('.')
                    if (dot <= 0 || dot == body.length - 1) null
                    else Episode(body.substring(0, dot), body.substring(dot + 1))
                }
                'c' -> Channel(body)
                'r' -> Recording(body)
                else -> null
            }
        }
    }
}
