package org.siloserver.silo.common.iptv.player

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import org.siloserver.silo.common.iptv.IptvCatchupWindow
import org.siloserver.silo.common.iptv.IptvChannelRef
import org.siloserver.silo.common.iptv.IptvError
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvResult
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.IptvSourceConfig
import org.siloserver.silo.common.iptv.IptvStreamRequest

/** What the live session needs from the repository (faked in tests). */
interface IptvLiveBackend {
    suspend fun liveStream(sourceId: String, channelId: String, recordRecent: Boolean): IptvResult<IptvStreamRequest>
    suspend fun catchupUrl(sourceId: String, channelId: String, startEpochMs: Long, durationMs: Long? = null): String?
}

/** The repository as the live session's backend. */
fun IptvRepository.asLiveBackend(): IptvLiveBackend = object : IptvLiveBackend {
    override suspend fun liveStream(sourceId: String, channelId: String, recordRecent: Boolean) =
        this@asLiveBackend.liveStream(sourceId, channelId, atEpochMs = null, recordRecent = recordRecent)

    override suspend fun catchupUrl(sourceId: String, channelId: String, startEpochMs: Long, durationMs: Long?) =
        this@asLiveBackend.catchupUrl(sourceId, channelId, startEpochMs, durationMs)
}

/** Whether a stream address answers (used between reconnect attempts). */
fun interface IptvStreamProbe {
    suspend fun answers(url: String, headers: Map<String, String>): Boolean
}

/**
 * Probes with a GET on the plain IPTV client (never Silo's), reading no body.
 * `file://` and other non-HTTP addresses count as answering.
 */
class OkHttpStreamProbe(client: OkHttpClient) : IptvStreamProbe {
    private val probeClient = client.newBuilder()
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    override suspend fun answers(url: String, headers: Map<String, String>): Boolean {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return true
        val request = runCatching {
            Request.Builder().url(url).apply {
                headers.forEach { (k, v) -> header(k, v) }
                if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) header("User-Agent", IptvSourceConfig.DEFAULT_USER_AGENT)
            }.build()
        }.getOrNull() ?: return false
        return withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { cont ->
                val call = probeClient.newCall(request)
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resume(false)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val ok = response.code < 400
                        response.close()
                        if (cont.isActive) cont.resume(ok)
                    }
                })
            }
        }
    }
}

/** Where a stream starts: [url] (never log it), its headers, live or archive from [startedAtEpochMs]. */
data class IptvPlayPoint(
    val url: String,
    val headers: Map<String, String>,
    val isLive: Boolean,
    /** Epoch ms the archive stream starts at (player position 0); null when live. */
    val startedAtEpochMs: Long? = null,
)

/** The seekable span of a catch-up channel and where playback is in it. */
data class IptvLiveTimeline(
    val windowStartEpochMs: Long,
    val windowEndEpochMs: Long,
    val positionEpochMs: Long,
    val isLive: Boolean,
) {
    val durationMs: Long get() = (windowEndEpochMs - windowStartEpochMs).coerceAtLeast(1)
    val positionFraction: Float get() = ((positionEpochMs - windowStartEpochMs).toFloat() / durationMs).coerceIn(0f, 1f)
    val behindLiveMs: Long get() = (windowEndEpochMs - positionEpochMs).coerceAtLeast(0)
}

/**
 * One tuned IPTV channel in the live player (port of Plezilo's
 * `IptvLiveSession`). Live by default; on a channel with catch-up the archive
 * spans `catchup-days` back from when the channel was tuned up to now, and
 * [streamAt] builds the archive address for any point in it (within
 * [LIVE_EDGE_SLACK_MS] of now plays live again). [recover] waits with back-off
 * (1, 2, 4, 8, 15 s), probing the address, before the player reopens.
 *
 * Zapping opens a new session ([open]); a session never changes channel.
 */
class IptvLiveSession private constructor(
    val channel: IptvShownChannel,
    private val live: IptvStreamRequest,
    private val backend: IptvLiveBackend,
    private val probe: IptvStreamProbe,
    private val nowMs: () -> Long,
    private val reconnectDelaysMs: List<Long>,
) {
    val ref: IptvChannelRef get() = channel.ref
    val headers: Map<String, String> get() = live.headers
    private val openedAtMs = nowMs()
    private val archiveDays: Int = (live.catchup?.days ?: 0).coerceIn(0, 30)

    /** Reconnect attempts since the stream last played. */
    var attempts: Int = 0
        private set

    /** What plays now (the last point handed to the player). */
    var playing: IptvPlayPoint = IptvPlayPoint(live.url, live.headers, isLive = true)
        private set

    /** The channel has an archive: the seek bar, Left/Right and "watch from start" work. */
    val canTimeShift: Boolean get() = archiveDays > 0

    /** The archive window now, or null without catch-up. */
    fun window(): IptvCatchupWindow? {
        if (archiveDays <= 0) return null
        return IptvCatchupWindow(openedAtMs - archiveDays * DAY_MS, nowMs(), archiveDays)
    }

    /** Whether [epochMs] is close enough to now to play live. */
    fun isLiveEdge(epochMs: Long): Boolean = epochMs >= nowMs() - LIVE_EDGE_SLACK_MS

    /**
     * The address for [offsetMs] after the window start (null: live), or null
     * when the channel has no archive or the archive address cannot be built.
     */
    suspend fun streamUrlAt(offsetMs: Long?): String? {
        if (offsetMs == null) return live.url
        val window = window() ?: return null
        return streamAt(window.startEpochMs + offsetMs)?.url
    }

    /**
     * The point to open for [epochMs] (null or within 45 s of now: live), or
     * null outside the archive. Remembers it as [playing].
     */
    suspend fun streamAt(epochMs: Long?): IptvPlayPoint? {
        if (epochMs == null || isLiveEdge(epochMs)) {
            return IptvPlayPoint(live.url, live.headers, isLive = true).also { playing = it }
        }
        val window = window() ?: return null
        val at = epochMs.coerceAtLeast(window.startEpochMs)
        val url = backend.catchupUrl(channel.channel.sourceId, channel.channel.id, at) ?: run {
            IptvLog.w("catch-up unavailable for this channel")
            return null
        }
        IptvLog.i("catch-up from ${(nowMs() - at) / 60_000} min ago opened")
        return IptvPlayPoint(url, live.headers, isLive = false, startedAtEpochMs = at).also { playing = it }
    }

    /** The wall-clock time on screen for a player position of [playerPositionMs]. */
    fun positionEpochMs(playerPositionMs: Long): Long {
        val start = playing.startedAtEpochMs ?: return nowMs()
        return (start + playerPositionMs.coerceAtLeast(0)).coerceAtMost(nowMs())
    }

    /** A fresh timeline (window and position), or null without catch-up. */
    fun timeline(playerPositionMs: Long): IptvLiveTimeline? {
        val window = window() ?: return null
        val position = positionEpochMs(playerPositionMs)
        return IptvLiveTimeline(window.startEpochMs, window.endEpochMs, position, isLive = playing.isLive)
    }

    /**
     * Where "watch from start" of [programme] (the one on now) begins, or null
     * when the channel has no archive or the start is outside it.
     */
    fun watchFromStartEpochMs(programme: IptvProgramme?): Long? {
        val p = programme ?: return null
        val window = window() ?: return null
        val start = p.startSec * 1000
        if (start < window.startEpochMs || start >= nowMs()) return null
        return start
    }

    /** The stream played: reconnect attempts start over. */
    fun onPlaying() {
        attempts = 0
    }

    /**
     * Reconnect with back-off: wait, check the address answers, and return
     * whether it did (the player reopens [playing] either way after the last
     * delay). Cancellable.
     */
    suspend fun recover(): Boolean {
        for (wait in reconnectDelaysMs) {
            attempts++
            delay(wait)
            if (probe.answers(playing.url, playing.headers)) {
                IptvLog.i("stream answers again after $attempts attempt(s)")
                return true
            }
            IptvLog.w("stream still down (attempt $attempts)")
        }
        return false
    }

    companion object {
        /** Behind-now slack that still counts as live. */
        const val LIVE_EDGE_SLACK_MS = IptvRepository.LIVE_EDGE_SLACK_MS
        private const val DAY_MS = 86_400_000L
        val DEFAULT_RECONNECT_DELAYS_MS = listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)

        /**
         * Tune [channel]: live, or from [atEpochMs] in its archive (more than
         * 45 s behind now). Fails `Invalid("outside the archive")` when the
         * point is older than the archive or the channel has none.
         */
        suspend fun open(
            backend: IptvLiveBackend,
            channel: IptvShownChannel,
            probe: IptvStreamProbe,
            atEpochMs: Long? = null,
            recordRecent: Boolean = true,
            nowMs: () -> Long = System::currentTimeMillis,
            reconnectDelaysMs: List<Long> = DEFAULT_RECONNECT_DELAYS_MS,
        ): IptvResult<Pair<IptvLiveSession, IptvPlayPoint>> {
            val request = when (val r = backend.liveStream(channel.channel.sourceId, channel.channel.id, recordRecent)) {
                is IptvResult.Failed -> return r
                is IptvResult.Ok -> r.value
            }
            val session = IptvLiveSession(channel, request, backend, probe, nowMs, reconnectDelaysMs)
            if (atEpochMs != null && !session.isLiveEdge(atEpochMs)) {
                val window = session.window()
                if (window == null || atEpochMs < window.startEpochMs) {
                    return IptvResult.Failed(IptvError.Invalid("outside the archive"))
                }
                val point = session.streamAt(atEpochMs)
                    ?: return IptvResult.Failed(IptvError.Invalid("no archive address"))
                return IptvResult.Ok(session to point)
            }
            return IptvResult.Ok(session to session.playing)
        }
    }
}
