package org.siloserver.silo.common.iptv.player.multiview

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import okhttp3.OkHttpClient
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.player.IptvMediaSources

/**
 * The multiview's players: up to four ExoPlayers (port of Plezilo's
 * `MultiviewPlugin`), each drawn by its own `PlayerView`. Same data path as
 * the live player ([IptvMediaSources]: plain IPTV OkHttp, the source's
 * headers, live TS flags, decoder fallback), plus a video size cap per box.
 *
 * Audio focus is taken once for the whole multiview (each ExoPlayer taking it
 * would make them pause each other). Stream addresses are never logged.
 * Main thread only.
 */
@OptIn(UnstableApi::class)
class ExoMultiviewBackend(
    context: Context,
    private val client: OkHttpClient,
) : MultiviewBackend {
    private val context = context.applicationContext

    private class Tile(val id: Int, val player: ExoPlayer, val trackSelector: DefaultTrackSelector) {
        var volume = 0f
    }

    private val tiles = LinkedHashMap<Int, Tile>()
    private var nextId = 1
    private val main = Handler(Looper.getMainLooper())
    private var focusRequest: AudioFocusRequest? = null
    private var legacyFocus = false
    private var pausedForFocus = false

    private val _events = MutableSharedFlow<MultiviewTileEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: Flow<MultiviewTileEvent> = _events.asSharedFlow()

    override fun playerOf(id: Int): Player? = tiles[id]?.player

    override suspend fun create(maxWidth: Int, maxHeight: Int): Int {
        check(tiles.size < MultiviewController.MAX_TILES) { "at most ${MultiviewController.MAX_TILES} tiles" }
        val trackSelector = DefaultTrackSelector(context).apply {
            setParameters(buildUponParameters().setMaxVideoSize(maxWidth, maxHeight))
        }
        val player = ExoPlayer.Builder(context)
            .setRenderersFactory(IptvMediaSources.renderers(context))
            .setTrackSelector(trackSelector)
            .setAudioAttributes(IptvMediaSources.movieAudio, /* handleAudioFocus = */ false)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.volume = 0f
        val id = nextId++
        tiles[id] = Tile(id, player, trackSelector)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> emit(MultiviewTileEvent(id, MultiviewTileEventKind.BUFFERING))
                    Player.STATE_READY -> emit(MultiviewTileEvent(id, MultiviewTileEventKind.PLAYING))
                    Player.STATE_ENDED -> emit(MultiviewTileEvent(id, MultiviewTileEventKind.ENDED))
                    else -> Unit
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width <= 0 || videoSize.height <= 0) return
                val displayWidth = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt().coerceAtLeast(1)
                emit(MultiviewTileEvent(id, MultiviewTileEventKind.SIZE, width = displayWidth, height = videoSize.height))
            }

            override fun onPlayerError(error: PlaybackException) {
                val tile = tiles[id] ?: return
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    tile.player.seekToDefaultPosition()
                    tile.player.prepare()
                    return
                }
                // The code name only: an IPTV error message can quote the stream address.
                IptvLog.w("multiview tile error ${error.errorCodeName}")
                emit(MultiviewTileEvent(id, MultiviewTileEventKind.ERROR, code = error.errorCodeName))
            }
        })
        return id
    }

    private fun emit(event: MultiviewTileEvent) {
        _events.tryEmit(event)
    }

    override suspend fun open(id: Int, url: String, headers: Map<String, String>) {
        val tile = tiles[id] ?: return
        tile.player.setMediaSource(IptvMediaSources.mediaSource(context, client, url, headers, isLive = true))
        tile.player.prepare()
        tile.player.playWhenReady = !pausedForFocus
        tile.player.volume = tile.volume
    }

    override suspend fun stop(id: Int) {
        tiles[id]?.player?.let {
            it.stop()
            it.clearMediaItems()
        }
    }

    override suspend fun setVolume(id: Int, volume: Float) {
        val tile = tiles[id] ?: return
        tile.volume = volume.coerceIn(0f, 1f)
        tile.player.volume = tile.volume
        if (tile.volume > 0f) requestFocus()
    }

    override suspend fun setMaxVideoSize(id: Int, width: Int, height: Int) {
        val tile = tiles[id] ?: return
        tile.trackSelector.setParameters(tile.trackSelector.buildUponParameters().setMaxVideoSize(width, height))
    }

    override suspend fun dispose(id: Int) {
        tiles[id]?.let(::disposeTile)
        if (tiles.isEmpty()) abandonFocus()
    }

    override suspend fun disposeAll() {
        tiles.values.toList().forEach(::disposeTile)
        abandonFocus()
    }

    private fun disposeTile(tile: Tile) {
        tiles.remove(tile.id)
        runCatching { tile.player.release() }.onFailure { IptvLog.w("multiview release failed (${it.javaClass.simpleName})") }
    }

    /** Pause every box while another app holds audio focus. */
    fun pauseAll(paused: Boolean) {
        tiles.values.forEach { it.player.playWhenReady = !paused }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                pausedForFocus = true
                pauseAll(true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> tiles.values.forEach { it.player.volume = it.volume * 0.2f }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (pausedForFocus) {
                    pausedForFocus = false
                    pauseAll(false)
                }
                tiles.values.forEach { it.player.volume = it.volume }
            }
        }
    }

    private fun requestFocus() {
        if (focusRequest != null || legacyFocus) return
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    PlatformAudioAttributes.Builder()
                        .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                        .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                .setOnAudioFocusChangeListener(focusListener, main)
                .build()
            audio.requestAudioFocus(request)
            focusRequest = request
        } else {
            @Suppress("DEPRECATION")
            audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            legacyFocus = true
        }
    }

    private fun abandonFocus() {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) focusRequest?.let(audio::abandonAudioFocusRequest)
        if (legacyFocus) {
            @Suppress("DEPRECATION")
            audio.abandonAudioFocus(focusListener)
        }
        focusRequest = null
        legacyFocus = false
        pausedForFocus = false
    }
}
