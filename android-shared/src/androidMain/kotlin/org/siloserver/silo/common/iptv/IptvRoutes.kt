package org.siloserver.silo.common.iptv

import java.net.URLEncoder

/**
 * Navigation routes shared by the phone and TV IPTV graphs. Each route has a
 * pattern (register it in a NavHost) and a builder (navigate to it). Path
 * arguments are URL-encoded by the builders; read them with
 * `backStackEntry.arguments?.getString(ARG_…)` (Navigation decodes them).
 * Optional arguments are query parameters: `startAt`/`resumeMs` as Long
 * (`-1` = none), `sourceId`/`channelId` as nullable strings.
 */
object IptvRoutes {
    const val ARG_SOURCE_ID = "sourceId"
    const val ARG_CHANNEL_ID = "channelId"
    const val ARG_ITEM_ID = "itemId"
    const val ARG_RECORDING_ID = "recordingId"
    const val ARG_START_AT = "startAt"
    const val ARG_RESUME_MS = "resumeMs"

    /** Value of a Long query argument that was not given. */
    const val NONE = -1L

    const val LIVE_TV = "iptv/livetv"
    const val LIVE_PLAYER = "iptv/live/{$ARG_SOURCE_ID}/{$ARG_CHANNEL_ID}?$ARG_START_AT={$ARG_START_AT}"
    const val VOD_PLAYER = "iptv/vod/{$ARG_SOURCE_ID}/{$ARG_ITEM_ID}?$ARG_RESUME_MS={$ARG_RESUME_MS}"
    const val RECORDING_PLAYER = "iptv/recording/{$ARG_RECORDING_ID}"
    const val MULTIVIEW = "iptv/multiview?$ARG_SOURCE_ID={$ARG_SOURCE_ID}&$ARG_CHANNEL_ID={$ARG_CHANNEL_ID}"

    /** The routes that play something: nothing else may start over them. */
    val PLAYERS = setOf(LIVE_PLAYER, VOD_PLAYER, RECORDING_PLAYER, MULTIVIEW)
    const val SETTINGS = "iptv/settings"
    const val ADD_SOURCE = "iptv/sources/add"
    const val SOURCE_SETTINGS = "iptv/sources/{$ARG_SOURCE_ID}"
    const val GROUP_EDITOR = "iptv/sources/{$ARG_SOURCE_ID}/groups"
    const val CHANNEL_EDITOR = "iptv/sources/{$ARG_SOURCE_ID}/channels"
    const val MOVIE_DETAIL = "iptv/movie/{$ARG_SOURCE_ID}/{$ARG_ITEM_ID}"
    const val SERIES_DETAIL = "iptv/series/{$ARG_SOURCE_ID}/{$ARG_ITEM_ID}"

    private fun e(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** The live player on [channelId] (zapping across the active scope's shown channels), optionally from an archive point. */
    fun livePlayer(sourceId: String, channelId: String, startAtEpochMs: Long? = null) =
        "iptv/live/${e(sourceId)}/${e(channelId)}?$ARG_START_AT=${startAtEpochMs ?: NONE}"

    /** Movies and episodes ([itemId] `m…` or `e…`). */
    fun vodPlayer(sourceId: String, itemId: String, resumeMs: Long? = null) =
        "iptv/vod/${e(sourceId)}/${e(itemId)}?$ARG_RESUME_MS=${resumeMs ?: NONE}"

    /** A finished local recording. */
    fun recordingPlayer(recordingId: String) = "iptv/recording/${e(recordingId)}"

    /** 2/4 multiview, optionally with a first channel. */
    fun multiview(sourceId: String? = null, channelId: String? = null): String {
        val params = buildList {
            if (sourceId != null) add("$ARG_SOURCE_ID=${e(sourceId)}")
            if (channelId != null) add("$ARG_CHANNEL_ID=${e(channelId)}")
        }
        return if (params.isEmpty()) "iptv/multiview" else "iptv/multiview?" + params.joinToString("&")
    }

    fun sourceSettings(sourceId: String) = "iptv/sources/${e(sourceId)}"
    fun addSource() = ADD_SOURCE
    fun groupEditor(sourceId: String) = "iptv/sources/${e(sourceId)}/groups"
    fun channelEditor(sourceId: String) = "iptv/sources/${e(sourceId)}/channels"
    fun movieDetail(sourceId: String, itemId: String) = "iptv/movie/${e(sourceId)}/${e(itemId)}"
    fun seriesDetail(sourceId: String, itemId: String) = "iptv/series/${e(sourceId)}/${e(itemId)}"
}
