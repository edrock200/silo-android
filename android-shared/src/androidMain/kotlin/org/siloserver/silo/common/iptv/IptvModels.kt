package org.siloserver.silo.common.iptv

import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.siloserver.silo.common.iptv.live.IptvCatchupMode

// ---------------------------------------------------------------------------
// Scope and sources
// ---------------------------------------------------------------------------

/**
 * Who sees a source: one Silo profile (server + account + profile). [key] is
 * what the database stores: sha256(`serverId|accountId|profileId`) in hex,
 * first 32 characters.
 */
data class IptvScope(val serverId: String, val accountId: String, val profileId: String) {
    val key: String = keyOf(serverId, accountId, profileId)

    companion object {
        fun keyOf(serverId: String, accountId: String, profileId: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest("$serverId|$accountId|$profileId".toByteArray())
            return digest.joinToString("") { "%02x".format(it) }.substring(0, 32)
        }
    }
}

@Serializable
enum class IptvSourceType {
    /** A playlist address (http, https). */
    @SerialName("m3u_url") M3U_URL,

    /** A playlist file the user picked, copied into app storage. */
    @SerialName("m3u_file") M3U_FILE,

    /** An Xtream Codes login. */
    @SerialName("xtream") XTREAM,
}

@Serializable
enum class IptvChannelNumbering {
    /** `tvg-chno` (Xtream `num`) where the playlist has one, else after the highest. */
    @SerialName("playlist") PLAYLIST,

    /** Always 1, 2, 3… in the shown order (the user's own numbers still win). */
    @SerialName("automatic") AUTOMATIC,
}

/**
 * Everything the user set for a source (Plezilo's `IptvConnection`). Stored as
 * JSON encrypted with [org.siloserver.silo.common.iptv.store.IptvSecretBox]:
 * it holds the playlist address, the Xtream login and the guide addresses.
 */
@Serializable
data class IptvSourceConfig(
    val type: IptvSourceType,
    val name: String,
    /** M3U address (http/https). */
    val m3uUrl: String = "",
    /** [IptvSourceType.M3U_FILE]: the app-storage copy of the picked file. */
    val m3uFilePath: String? = null,
    /** The picked file's display name. */
    val m3uFileName: String? = null,
    val xtreamServer: String = "",
    val xtreamUsername: String = "",
    val xtreamPassword: String = "",
    /** `ts` or `m3u8` for Xtream live streams. */
    val xtreamOutput: String = "ts",
    /** Xtream catch-up through `streaming/timeshift.php` instead of `/timeshift/…`. */
    val xtreamTimeshiftPhp: Boolean = false,
    /** Guide addresses the user added (XMLTV, gzip allowed). */
    val epgUrls: List<String> = emptyList(),
    /** Also read the guide the source names itself (`url-tvg`, Xtream `xmltv.php`). */
    val useSourceEpg: Boolean = true,
    val userAgent: String? = null,
    val referrer: String? = null,
    val playlistRefreshHours: Int = 24,
    val epgRefreshHours: Int = 12,
    /** Minutes added to every guide time of this source. */
    val epgShiftMinutes: Int = 0,
    /** Guide days kept before now (catch-up) and after. */
    val epgPastDays: Int = 2,
    val epgFutureDays: Int = 3,
    val numbering: IptvChannelNumbering = IptvChannelNumbering.PLAYLIST,
    /** Xtream: also read movies and series. */
    val includeVod: Boolean = true,
    /** M3U: entries that look like movie files become movies instead of channels. */
    val m3uMoviesAsVod: Boolean = false,
    /** Group names hidden until the IPTV PIN unlocks them (parental lock). */
    val lockedGroups: List<String> = emptyList(),
) {
    val isXtream: Boolean get() = type == IptvSourceType.XTREAM

    /** The playlist to read: the file copy or the address. */
    val playlistAddress: String get() = if (type == IptvSourceType.M3U_FILE) m3uFilePath.orEmpty() else m3uUrl

    /** Whether the source can have movies or series. */
    val hasVod: Boolean get() = if (isXtream) includeVod else m3uMoviesAsVod

    /** User-Agent / Referer sent with every request of this source. */
    fun requestHeaders(): Map<String, String> = buildMap {
        put("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: DEFAULT_USER_AGENT)
        referrer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
    }

    /** Headers for the source's streams (only what the user set; the player adds its default UA). */
    fun streamHeaders(): Map<String, String> = buildMap {
        userAgent?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
        referrer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
    }

    /** A short subtitle without the login: `Xtream · host`, `M3U · file.m3u`. */
    val displaySubtitle: String
        get() = when (type) {
            IptvSourceType.XTREAM -> hostOf(xtreamServer)?.let { "Xtream · $it" } ?: "Xtream"
            IptvSourceType.M3U_FILE -> m3uFileName?.let { "M3U · $it" } ?: "M3U"
            IptvSourceType.M3U_URL -> hostOf(m3uUrl)?.let { "M3U · $it" } ?: "M3U"
        }

    companion object {
        const val DEFAULT_USER_AGENT = "Silo"

        private fun hostOf(url: String): String? {
            val t = url.trim().let { if (it.contains("://")) it else "http://$it" }
            val host = t.substringAfter("://").substringBefore('/').substringBefore('?').substringAfterLast('@')
                .substringBefore(':')
            return host.ifBlank { null }
        }
    }
}

/** A source of the active scope. */
data class IptvSource(
    val id: String,
    val scopeKey: String,
    val sortIndex: Int,
    val enabled: Boolean,
    val createdAtMs: Long,
    val config: IptvSourceConfig,
) {
    val name: String get() = config.name

    companion object {
        private val random = SecureRandom()

        /** A fresh id: `iptv-<time base36><6 random base36>`. */
        fun newId(nowMs: Long = System.currentTimeMillis()): String {
            val salt = (1..6).joinToString("") { random.nextInt(36).toString(36) }
            return "iptv-${nowMs.toString(36)}$salt"
        }
    }
}

// ---------------------------------------------------------------------------
// Live
// ---------------------------------------------------------------------------

enum class IptvGroupKind(val id: String) {
    LIVE("live"), MOVIE("movie"), SERIES("series");

    companion object {
        fun parse(raw: String?): IptvGroupKind = entries.firstOrNull { it.id == raw } ?: LIVE
    }
}

/** A channel of one source and the source. Channel ids are unique within a source only. */
data class IptvChannelRef(val sourceId: String, val channelId: String)

/**
 * One channel as imported, with the user's overrides applied when read from
 * the store.
 */
data class IptvChannel(
    val sourceId: String,
    val id: String,
    /** The user's rename, else the playlist's name. */
    val name: String,
    val sortIndex: Int,
    val originalName: String? = null,
    /** The user's number (override), if any. */
    val number: String? = null,
    /** `tvg-chno` / Xtream `num`. */
    val playlistNumber: String? = null,
    val group: String? = null,
    val logo: String? = null,
    /** Stream address; empty for Xtream channels (built from the login when played). */
    val url: String = "",
    val tvgId: String? = null,
    val tvgName: String? = null,
    val tvgShiftHours: Double? = null,
    val catchupMode: IptvCatchupMode = IptvCatchupMode.NONE,
    val catchupDays: Int? = null,
    val catchupSource: String? = null,
    val radio: Boolean = false,
    /** The entry's own stream headers (`#EXTVLCOPT`, `|User-Agent=`…). */
    val headers: Map<String, String> = emptyMap(),
    val xtreamId: String? = null,
    /** The guide channel read (the user's choice, else the match). */
    val epgChannelId: String? = null,
    val manualEpgId: String? = null,
    val hidden: Boolean = false,
    /** The user's extra guide shift for this channel. */
    val shiftMinutes: Int = 0,
) {
    val ref: IptvChannelRef get() = IptvChannelRef(sourceId, id)

    /**
     * Key the channel's programmes are stored under: the guide channel, else
     * (an Xtream channel without one) `xs:<stream id>` for the per-channel guide.
     */
    val guideKey: String? get() = epgChannelId ?: xtreamId?.let { "xs:$it" }

    val hasCatchup: Boolean get() = catchupMode != IptvCatchupMode.NONE && (catchupDays ?: 0) > 0
}

/** A channel as Live TV and the player show it, with its number. */
data class IptvShownChannel(val channel: IptvChannel, val number: String) {
    val ref: IptvChannelRef get() = channel.ref
}

/** A category of channels, movies or series. [id] is the name for live groups, the category id for VOD. */
data class IptvGroup(
    val sourceId: String,
    val kind: IptvGroupKind,
    val id: String,
    val name: String,
    val sortIndex: Int,
    val hidden: Boolean = false,
    /** Parental lock (live groups, by name). */
    val locked: Boolean = false,
    val count: Int = 0,
)

/**
 * A guide entry. Times are epoch SECONDS (as XMLTV), already shifted when read
 * through [IptvRepository]; raw in the store.
 */
data class IptvProgramme(
    /** The guide key it is stored under ([IptvChannel.guideKey]). */
    val epgChannelId: String,
    val startSec: Long,
    val stopSec: Long,
    val title: String,
    val subTitle: String? = null,
    val description: String? = null,
    val category: String? = null,
    val icon: String? = null,
    /** `onscreen` episode label, or `S01E02` built from `xmltv_ns`. */
    val episode: String? = null,
    val season: Int? = null,
    val episodeNumber: Int? = null,
    val rating: String? = null,
    val year: Int? = null,
    /** XMLTV `<new/>`. */
    val isNew: Boolean = false,
) {
    fun shifted(seconds: Long): IptvProgramme =
        if (seconds == 0L) this else copy(startSec = startSec + seconds, stopSec = stopSec + seconds)

    val durationSec: Long get() = stopSec - startSec
}

/** What is on now and next on a channel. */
data class IptvNowNext(val now: IptvProgramme?, val next: IptvProgramme?) {
    companion object {
        val EMPTY = IptvNowNext(null, null)
    }
}

/** A programme found by search, with the channel that shows it. */
data class IptvProgrammeHit(val channel: IptvShownChannel, val programme: IptvProgramme)

// ---------------------------------------------------------------------------
// VOD
// ---------------------------------------------------------------------------

/** An Xtream movie or series row (or an M3U movie file). */
data class IptvVodRow(
    val sourceId: String,
    val kind: IptvGroupKind,
    /** Row id: the Xtream stream/series id, or `m<hash>` for an M3U movie. */
    val id: String,
    val name: String,
    val sortIndex: Int,
    val categoryId: String? = null,
    val poster: String? = null,
    val rating: Double? = null,
    val year: Int? = null,
    /** Epoch seconds. */
    val added: Long? = null,
    val extension: String? = null,
    val plot: String? = null,
    val genre: String? = null,
    /** M3U movies only: the entry's address. Xtream rows never store an address. */
    val url: String? = null,
    val headers: Map<String, String> = emptyMap(),
) {
    /** The item id ([IptvItemId]): `m<id>` for a movie, `s<id>` for a series. */
    val itemId: String get() = if (kind == IptvGroupKind.SERIES) "s$id" else "m$id"
}

enum class IptvVodSort { PLAYLIST, NAME, ADDED, RATING, YEAR }

data class IptvVodPage(
    val rows: List<IptvVodRow>,
    val total: Int,
    /** Progress of the rows that have some, by [IptvVodRow.itemId]. */
    val progress: Map<String, IptvProgress>,
)

/** Locally kept playback state of a movie or episode. */
data class IptvProgress(
    val sourceId: String,
    val itemId: String,
    val positionMs: Long,
    val durationMs: Long,
    val watched: Boolean,
    /** Epoch milliseconds. */
    val updatedAtMs: Long,
    /** The item as played (title, artwork, parent…), for Continue Watching without the provider. */
    val meta: Map<String, String> = emptyMap(),
)

data class IptvMovieDetail(
    val sourceId: String,
    val itemId: String,
    val streamId: String,
    val title: String,
    val originalTitle: String? = null,
    val plot: String? = null,
    val year: Int? = null,
    val releaseDate: String? = null,
    val poster: String? = null,
    val backdrops: List<String> = emptyList(),
    val durationMs: Long? = null,
    val rating: Double? = null,
    val genres: List<String> = emptyList(),
    val directors: List<String> = emptyList(),
    val cast: List<String> = emptyList(),
    val countries: List<String> = emptyList(),
    val contentRating: String? = null,
    val trailerYoutubeId: String? = null,
    val tmdbId: String? = null,
    val categoryId: String? = null,
    val extension: String = "mp4",
    val progress: IptvProgress? = null,
)

data class IptvSeason(
    val number: Int,
    val name: String?,
    val overview: String?,
    val cover: String?,
    val episodeCount: Int,
    val watchedCount: Int,
)

data class IptvSeriesDetail(
    val sourceId: String,
    val itemId: String,
    val seriesId: String,
    val title: String,
    val plot: String? = null,
    val year: Int? = null,
    val releaseDate: String? = null,
    val poster: String? = null,
    val backdrops: List<String> = emptyList(),
    val rating: Double? = null,
    val genres: List<String> = emptyList(),
    val directors: List<String> = emptyList(),
    val cast: List<String> = emptyList(),
    val trailerYoutubeId: String? = null,
    val tmdbId: String? = null,
    val categoryId: String? = null,
    val seasons: List<IptvSeason> = emptyList(),
    val episodeCount: Int = 0,
    val watchedCount: Int = 0,
)

data class IptvEpisode(
    val sourceId: String,
    val itemId: String,
    val seriesId: String,
    val episodeId: String,
    val season: Int,
    val number: Int?,
    val title: String,
    val seriesTitle: String?,
    val plot: String? = null,
    val thumb: String? = null,
    val airDate: String? = null,
    val durationMs: Long? = null,
    val rating: Double? = null,
    val extension: String = "mp4",
    val progress: IptvProgress? = null,
)

// ---------------------------------------------------------------------------
// Playback
// ---------------------------------------------------------------------------

/**
 * The archive a channel offers: from [startEpochMs] (catch-up days back) to
 * [endEpochMs] (now, when asked).
 */
data class IptvCatchupWindow(val startEpochMs: Long, val endEpochMs: Long, val days: Int)

/**
 * What the player opens. [headers] go to every request of the stream
 * (source and channel User-Agent / Referer); the player's own client adds
 * nothing of Silo's. Never log [url].
 */
data class IptvStreamRequest(
    val url: String,
    val headers: Map<String, String>,
    val isLive: Boolean,
    /** Live channels with catch-up; null otherwise. */
    val catchup: IptvCatchupWindow? = null,
    /** The archive start actually opened (a catch-up request), epoch ms. */
    val startedAtEpochMs: Long? = null,
)

// ---------------------------------------------------------------------------
// Reminders and recordings (data only; the recorder is separate)
// ---------------------------------------------------------------------------

data class IptvReminder(
    val sourceId: String,
    val channelId: String,
    val startSec: Long,
    val stopSec: Long,
    val title: String,
    val channelName: String? = null,
)

enum class IptvRecordingState(val id: String) {
    SCHEDULED("scheduled"), RECORDING("recording"), COMPLETED("completed"), FAILED("failed"), CANCELLED("cancelled");

    companion object {
        fun parse(raw: String?): IptvRecordingState = entries.firstOrNull { it.id == raw } ?: FAILED
    }
}

data class IptvRecording(
    val id: String,
    val sourceId: String,
    val channelId: String,
    val channelName: String?,
    val title: String,
    val startSec: Long,
    val stopSec: Long,
    val state: IptvRecordingState,
    /** The recorded file, once recording started. */
    val path: String? = null,
    val bytes: Long = 0,
    /** `interrupted`, `missed`, an HTTP status… */
    val error: String? = null,
    /** The series rule that scheduled it. */
    val ruleId: String? = null,
    /** The guide's episode label, for a rule's duplicate check. */
    val episode: String? = null,
)

/** "Record series": every airing of [title] on its channel (or any), new only if asked, keeping [keepLast] (0 = all). */
data class IptvRecordingRule(
    val id: String,
    val sourceId: String,
    val title: String,
    val channelId: String,
    val channelName: String?,
    val anyChannel: Boolean = false,
    val newOnly: Boolean = false,
    val keepLast: Int = 0,
    /** Epoch seconds. */
    val createdAtSec: Long,
)

// ---------------------------------------------------------------------------
// Refresh state
// ---------------------------------------------------------------------------

/** The outcome of the last playlist, guide or VOD refresh of a source (epoch ms). */
data class IptvSyncRecord(
    val lastSuccessMs: Long? = null,
    val lastAttemptMs: Long? = null,
    val error: String? = null,
    val count: Int = 0,
)

enum class IptvSyncPhase { IDLE, PLAYLIST, MOVIES, SERIES, GUIDE, MATCHING, DONE, FAILED }

/** How the source's own guide went (meta `guide_state`). */
@Serializable
data class IptvGuideState(
    /** `ok`, `empty`, `failed` or `none`. */
    val own: String = "none",
    val error: String? = null,
    val programmes: Int = 0,
)

data class IptvRefreshStatus(
    val running: Boolean = false,
    val phase: IptvSyncPhase = IptvSyncPhase.IDLE,
    /** Rows read so far in [phase]. */
    val count: Int = 0,
    /** A failure ([phase] FAILED) or note; safe to show. */
    val message: String? = null,
    val playlist: IptvSyncRecord = IptvSyncRecord(),
    val guide: IptvSyncRecord = IptvSyncRecord(),
    val vod: IptvSyncRecord = IptvSyncRecord(),
    val guideState: IptvGuideState? = null,
)

/** What a refresh reads. */
enum class IptvRefreshKind(val playlist: Boolean, val guide: Boolean, val vod: Boolean) {
    /** Channels, then the guide, then (Xtream) movies and series. */
    ALL(true, true, true),
    /** Channels only (adding a source: then [GUIDE_AND_VOD]). */
    PLAYLIST(true, false, false),
    GUIDE(false, true, false),
    VOD(false, false, true),
    GUIDE_AND_VOD(false, true, true),
}

// ---------------------------------------------------------------------------
// Errors
// ---------------------------------------------------------------------------

/** Typed failures surfaced to the UI (which maps them to strings). Never carries an address. */
sealed class IptvError {
    /** The provider refused the username/password (Xtream `auth: 0`, HTTP 401/403). */
    data object LoginRefused : IptvError()
    data object Timeout : IptvError()
    data object NotJson : IptvError()
    data object NoChannels : IptvError()
    data object FileNotFound : IptvError()
    data class Http(val status: Int) : IptvError()
    data class Network(val detail: String) : IptvError()
    data class Invalid(val reason: String) : IptvError()
    data class Unknown(val detail: String) : IptvError()

    companion object {
        /** Maps a refresh/sync message (as stored in sync_state.error) to a typed error. */
        fun fromMessage(message: String?): IptvError? = when {
            message == null -> null
            message == "login refused" -> LoginRefused
            message == "timeout" || message == "stalled" -> Timeout
            message == "not json" -> NotJson
            message == "the playlist has no channels" -> NoChannels
            message == "file not found" -> FileNotFound
            message.startsWith("HTTP ") -> message.removePrefix("HTTP ").toIntOrNull()?.let(::Http) ?: Unknown(message)
            message.startsWith("connection failed") -> Network(message)
            else -> Unknown(message)
        }
    }
}

sealed class IptvResult<out T> {
    data class Ok<T>(val value: T) : IptvResult<T>()
    data class Failed(val error: IptvError) : IptvResult<Nothing>()
}
