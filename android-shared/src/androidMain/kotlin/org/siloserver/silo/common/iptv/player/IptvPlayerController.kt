package org.siloserver.silo.common.iptv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvSourceConfig
import org.siloserver.silo.common.player.FfmpegAudioSupport

/**
 * Builds ExoPlayer media sources and renderers for IPTV, shared by the live,
 * VOD and multiview players.
 *
 * Data goes through the plain IPTV OkHttp client (`IptvHttp.client`), never
 * Silo's authenticated stack, so no Silo credential reaches an IPTV host. The
 * source's and channel's headers are set with `setDefaultRequestProperties`;
 * the factory never gets a user agent of its own (that would replace the
 * source's). Default User-Agent "Silo" when the headers have none.
 */
@OptIn(UnstableApi::class)
object IptvMediaSources {
    fun mediaSource(
        context: Context,
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        isLive: Boolean,
    ): MediaSource {
        val request = headers.toMutableMap()
        if (request.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            request["User-Agent"] = IptvSourceConfig.DEFAULT_USER_AGENT
        }
        val http = OkHttpDataSource.Factory(client).setDefaultRequestProperties(request)
        // file:// (recordings) and content:// go through the default data source; http(s) through OkHttp.
        val data = DefaultDataSource.Factory(context, http)
        val tsFlags = if (isLive) {
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        } else {
            0
        }
        val extractors = DefaultExtractorsFactory().setTsExtractorFlags(tsFlags)
        val item = MediaItem.Builder().setUri(url)
        mimeTypeOf(url)?.let(item::setMimeType)
        return DefaultMediaSourceFactory(data, extractors).createMediaSource(item.build())
    }

    /** HLS by its address (`.m3u8`, `/hls/`, Xtream `output=m3u8`), else let ExoPlayer sniff. */
    fun mimeTypeOf(url: String): String? {
        val lower = url.lowercase(Locale.ROOT)
        val path = lower.substringBefore('?')
        val query = lower.substringAfter('?', "")
        return when {
            path.endsWith(".m3u8") || path.endsWith(".m3u") || path.contains("/hls/") -> MimeTypes.APPLICATION_M3U8
            query.contains("output=m3u8") || query.contains("type=m3u8") -> MimeTypes.APPLICATION_M3U8
            path.endsWith(".ts") -> MimeTypes.VIDEO_MP2T
            else -> null
        }
    }

    private val ffmpegAvailable: Boolean by lazy { runCatching { FfmpegAudioSupport.isAvailable() }.getOrDefault(false) }

    /**
     * Renderers as the Silo player builds them where it is cheap: decoder
     * fallback on, the FFmpeg audio extension when it loads (fills codec gaps
     * such as MP2/AC3 on boxes without them), and the hardware HEVC decoder
     * preferred over the software one.
     */
    fun renderers(context: Context): DefaultRenderersFactory = DefaultRenderersFactory(context).apply {
        setEnableDecoderFallback(true)
        setExtensionRendererMode(
            if (ffmpegAvailable) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF,
        )
        setMediaCodecSelector { mimeType, secure, tunneling ->
            val infos = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, secure, tunneling)
            if (mimeType == MimeTypes.VIDEO_H265) infos.filter { it.hardwareAccelerated }.ifEmpty { infos } else infos
        }
    }

    val movieAudio: AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()
}

/** An audio or subtitle track the viewer can pick. */
data class IptvTrackOption(
    /** `C.TRACK_TYPE_AUDIO` or `C.TRACK_TYPE_TEXT`. */
    val type: Int,
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean,
)

/** What the IPTV player is doing. */
data class IptvPlaybackState(
    val phase: Phase = Phase.IDLE,
    val playWhenReady: Boolean = true,
    val isPlaying: Boolean = false,
    /** Media3 error code name of the last failure (never its message, which can quote the address). */
    val errorCode: String? = null,
    /** Bumped on every failure or end, so a repeat of the same code is still seen. */
    val failureSerial: Int = 0,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    /** Bumped whenever the tracks change (audio/subtitle pickers re-read). */
    val tracksSerial: Int = 0,
) {
    enum class Phase { IDLE, BUFFERING, READY, ENDED, FAILED }
}

/**
 * Owns the one ExoPlayer of the IPTV live or VOD player. Plain IPTV HTTP (see
 * [IptvMediaSources]), HLS and progressive TS/MP4/MKV (DASH is not bundled in
 * the app), live TS flags, decoder fallback, audio focus handled by ExoPlayer,
 * a network wake lock while playing. Errors are reported by code name only.
 *
 * Create and use on the main thread; [release] when done.
 */
@OptIn(UnstableApi::class)
class IptvPlayerController(
    private val context: Context,
    private val client: OkHttpClient,
) {
    private val trackSelector = DefaultTrackSelector(context)
    private val _state = MutableStateFlow(IptvPlaybackState())
    val state: StateFlow<IptvPlaybackState> = _state.asStateFlow()

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setRenderersFactory(IptvMediaSources.renderers(context))
        .setTrackSelector(trackSelector)
        .setAudioAttributes(IptvMediaSources.movieAudio, /* handleAudioFocus = */ true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()

    private var currentIsLive = false
    private var released = false

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            _state.update {
                when (playbackState) {
                    Player.STATE_BUFFERING -> it.copy(phase = IptvPlaybackState.Phase.BUFFERING)
                    Player.STATE_READY -> it.copy(phase = IptvPlaybackState.Phase.READY, errorCode = null)
                    Player.STATE_ENDED -> it.copy(phase = IptvPlaybackState.Phase.ENDED, failureSerial = it.failureSerial + 1)
                    else -> if (it.phase == IptvPlaybackState.Phase.FAILED) it else it.copy(phase = IptvPlaybackState.Phase.IDLE)
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            _state.update { it.copy(playWhenReady = playWhenReady) }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width <= 0 || videoSize.height <= 0) return
            val width = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt().coerceAtLeast(1)
            _state.update { it.copy(videoWidth = width, videoHeight = videoSize.height) }
        }

        override fun onTracksChanged(tracks: Tracks) {
            _state.update { it.copy(tracksSerial = it.tracksSerial + 1) }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                // A live window that moved on: rejoin at the live edge.
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            // The code name only: an IPTV error message can quote the stream address.
            IptvLog.w("player error ${error.errorCodeName} live=$currentIsLive")
            _state.update {
                it.copy(phase = IptvPlaybackState.Phase.FAILED, errorCode = error.errorCodeName, failureSerial = it.failureSerial + 1)
            }
        }
    }

    init {
        player.addListener(listener)
    }

    /** Open [url] (never logged) with [headers]; archive and VOD start at [startPositionMs]. */
    fun open(url: String, headers: Map<String, String>, isLive: Boolean, startPositionMs: Long = 0L, playWhenReady: Boolean = true) {
        if (released) return
        currentIsLive = isLive
        _state.update { it.copy(phase = IptvPlaybackState.Phase.BUFFERING, errorCode = null, videoWidth = 0, videoHeight = 0) }
        player.setMediaSource(IptvMediaSources.mediaSource(context, client, url, headers, isLive), startPositionMs.coerceAtLeast(0))
        player.prepare()
        player.playWhenReady = playWhenReady
    }

    fun open(point: IptvPlayPoint) = open(point.url, point.headers, point.isLive)

    /** Stop and drop the stream (the player stays usable). */
    fun stop() {
        if (released) return
        player.stop()
        player.clearMediaItems()
        _state.update { it.copy(phase = IptvPlaybackState.Phase.IDLE, isPlaying = false) }
    }

    /** Pause or resume without dropping the stream (VOD in the background). */
    fun setPlaying(playing: Boolean) {
        if (!released) player.playWhenReady = playing
    }

    /** Whether playback is meant to run (playing or buffering towards it). */
    val playWhenReady: Boolean get() = !released && player.playWhenReady

    fun togglePlayPause() {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.playWhenReady = !player.playWhenReady
    }

    val positionMs: Long get() = if (released) 0 else player.currentPosition.coerceAtLeast(0)
    val durationMs: Long get() = if (released) 0 else player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0

    fun seekTo(positionMs: Long) {
        if (!released) player.seekTo(positionMs.coerceAtLeast(0))
    }

    /** The audio (`C.TRACK_TYPE_AUDIO`) or subtitle (`C.TRACK_TYPE_TEXT`) tracks on offer. */
    fun tracks(type: Int): List<IptvTrackOption> {
        if (released) return emptyList()
        val out = ArrayList<IptvTrackOption>()
        player.currentTracks.groups.forEachIndexed { g, group ->
            if (group.type != type) return@forEachIndexed
            for (t in 0 until group.length) {
                if (!group.isTrackSupported(t)) continue
                out += IptvTrackOption(type, g, t, labelOf(group.getTrackFormat(t), out.size + 1), group.isTrackSelected(t))
            }
        }
        return out
    }

    /** Whether subtitles are switched off. */
    val subtitlesOff: Boolean
        get() = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)

    fun selectTrack(option: IptvTrackOption) {
        val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(option.type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            .build()
    }

    fun disableSubtitles() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }

    fun release() {
        if (released) return
        released = true
        player.removeListener(listener)
        player.release()
    }

    private fun labelOf(format: Format, ordinal: Int): String {
        val parts = ArrayList<String>()
        format.label?.takeIf { it.isNotBlank() }?.let(parts::add)
        val language = format.language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }
        if (language != null) {
            val name = Locale.forLanguageTag(language).displayLanguage.takeIf { it.isNotBlank() } ?: language
            if (parts.none { it.equals(name, ignoreCase = true) }) parts += name
        }
        if (format.channelCount > 0 && MimeTypes.isAudio(format.sampleMimeType)) {
            parts += when (format.channelCount) {
                1 -> "Mono"
                2 -> "Stereo"
                6 -> "5.1"
                8 -> "7.1"
                else -> "${format.channelCount} ch"
            }
        }
        return parts.joinToString(" · ").ifEmpty { "#$ordinal" }
    }
}
