package org.siloserver.silo.common.iptv.player

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.siloserver.silo.common.iptv.IptvEpisode
import org.siloserver.silo.common.iptv.IptvError
import org.siloserver.silo.common.iptv.IptvItemId
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvResult
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvStreamRequest
import org.siloserver.silo.common.iptv.sync.IptvHttp

/** Keys of `IptvProgress.meta` the VOD player writes (Continue Watching reads them). */
object IptvProgressMeta {
    const val TITLE = "title"
    const val SUBTITLE = "subtitle"
    const val THUMB = "thumb"
}

/** What the VOD/recording player plays. */
sealed class IptvVodTarget {
    data class Item(val sourceId: String, val itemId: String, val resumeMs: Long? = null) : IptvVodTarget()
    data class Recording(val recordingId: String) : IptvVodTarget()
}

data class IptvVodUiState(
    val loading: Boolean = true,
    val title: String = "",
    val subtitle: String? = null,
    val error: IptvError? = null,
    /** Media3 error code name of a playback failure. */
    val errorCode: String? = null,
    val failed: Boolean = false,
    /** The next episode of a series, when there is one. */
    val nextEpisode: IptvEpisode? = null,
    /** Show "Next episode" (last 30 s, or the end). */
    val showNextPrompt: Boolean = false,
    /** Playback reached the end with nothing next: the screen leaves. */
    val finished: Boolean = false,
    val isRecording: Boolean = false,
)

/**
 * Movies, episodes and finished recordings. Resumes from the saved progress
 * (or the route's `resumeMs`), saves progress every 10 s and on exit with the
 * title and picture for Continue Watching, offers the next episode of a series.
 */
class IptvVodPlayerViewModel(
    context: Context,
    private val repository: IptvRepository,
    http: IptvHttp,
    /** Outlives the screen: the last progress write runs here. */
    private val appScope: CoroutineScope,
) : ViewModel() {
    val controller = IptvPlayerController(context.applicationContext, http.client)

    private val _state = MutableStateFlow(IptvVodUiState())
    val state: StateFlow<IptvVodUiState> = _state.asStateFlow()

    private var target: IptvVodTarget? = null
    private var meta: Map<String, String> = emptyMap()
    private var request: IptvStreamRequest? = null
    private var saveJob: Job? = null
    private var promptDismissed = false
    private var backgrounded = false
    private var resumeOnForeground = false

    init {
        viewModelScope.launch {
            controller.state.distinctUntilChangedBy { Pair(it.phase, it.failureSerial) }.collect { s ->
                when (s.phase) {
                    IptvPlaybackState.Phase.READY -> _state.update { it.copy(loading = false, failed = false, errorCode = null) }
                    IptvPlaybackState.Phase.FAILED -> _state.update { it.copy(loading = false, failed = true, errorCode = s.errorCode) }
                    IptvPlaybackState.Phase.ENDED -> {
                        saveProgress(controller.durationMs, controller.durationMs)
                        if (_state.value.nextEpisode != null) {
                            _state.update { it.copy(showNextPrompt = true) }
                        } else {
                            _state.update { it.copy(finished = true) }
                        }
                    }
                    else -> Unit
                }
            }
        }
        // Progress every 10 s while playing; the next-episode prompt near the end.
        viewModelScope.launch {
            var lastSave = 0L
            while (true) {
                delay(1_000)
                val position = controller.positionMs
                val duration = controller.durationMs
                val now = System.currentTimeMillis()
                if (controller.state.value.isPlaying && now - lastSave >= SAVE_EVERY_MS) {
                    lastSave = now
                    saveProgress(position, duration)
                }
                val next = _state.value.nextEpisode
                if (next != null && !promptDismissed && duration > 0 && duration - position <= NEXT_PROMPT_MS &&
                    !_state.value.showNextPrompt
                ) {
                    _state.update { it.copy(showNextPrompt = true) }
                }
            }
        }
    }

    /** Route arguments; once. */
    fun start(target: IptvVodTarget) {
        if (this.target != null) return
        open(target)
    }

    private fun open(target: IptvVodTarget) {
        this.target = target
        promptDismissed = false
        _state.value = IptvVodUiState(loading = true, isRecording = target is IptvVodTarget.Recording)
        viewModelScope.launch {
            try {
                when (target) {
                    is IptvVodTarget.Recording -> openRecording(target)
                    is IptvVodTarget.Item -> openItem(target)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                IptvLog.w("vod not opened (${e.javaClass.simpleName})")
                _state.update { it.copy(loading = false, failed = true, error = IptvError.Unknown(e.javaClass.simpleName)) }
            }
        }
    }

    private suspend fun openRecording(target: IptvVodTarget.Recording) {
        val recording = repository.recording(target.recordingId)
        val stream = repository.recordingStream(target.recordingId)
        _state.update { it.copy(title = recording?.title.orEmpty(), subtitle = recording?.channelName) }
        if (stream == null) {
            _state.update { it.copy(loading = false, failed = true, error = IptvError.FileNotFound) }
            return
        }
        request = stream
        controller.open(stream.url, stream.headers, isLive = false)
    }

    private suspend fun openItem(target: IptvVodTarget.Item) {
        val parsed = IptvItemId.parse(target.itemId)
        loadMeta(target, parsed)
        when (val r = repository.vodStream(target.sourceId, target.itemId)) {
            is IptvResult.Failed -> {
                IptvLog.w("vod not opened (${r.error.javaClass.simpleName})")
                _state.update { it.copy(loading = false, failed = true, error = r.error) }
            }
            is IptvResult.Ok -> {
                request = r.value
                // No resumeMs: the saved position; 0: from the beginning.
                val resume = target.resumeMs?.takeIf { it != IptvRoutes.NONE }?.coerceAtLeast(0)
                    ?: repository.progress(target.sourceId, target.itemId)?.takeIf { !it.watched }?.positionMs
                    ?: 0L
                controller.open(r.value.url, r.value.headers, isLive = false, startPositionMs = resume)
            }
        }
    }

    private suspend fun loadMeta(target: IptvVodTarget.Item, parsed: IptvItemId?) {
        when (parsed) {
            is IptvItemId.Movie -> {
                val movie = (repository.movie(target.sourceId, target.itemId) as? IptvResult.Ok)?.value
                meta = buildMap {
                    movie?.title?.let { put(IptvProgressMeta.TITLE, it) }
                    movie?.poster?.let { put(IptvProgressMeta.THUMB, it) }
                }
                _state.update { it.copy(title = movie?.title.orEmpty(), subtitle = movie?.year?.toString()) }
            }
            is IptvItemId.Episode -> {
                val episodes = (repository.episodes(target.sourceId, "s${parsed.seriesId}") as? IptvResult.Ok)?.value.orEmpty()
                val index = episodes.indexOfFirst { it.itemId == target.itemId || it.episodeId == parsed.episodeId }
                val episode = episodes.getOrNull(index)
                val label = episode?.let { e -> listOfNotNull("S${e.season}", e.number?.let { "E$it" }).joinToString(" ") }
                val subtitle = episode?.let { e -> listOfNotNull(label, e.title.takeIf { t -> t.isNotBlank() }).joinToString(" · ") }
                meta = buildMap {
                    (episode?.seriesTitle ?: episode?.title)?.let { put(IptvProgressMeta.TITLE, it) }
                    subtitle?.let { put(IptvProgressMeta.SUBTITLE, it) }
                    episode?.thumb?.let { put(IptvProgressMeta.THUMB, it) }
                }
                _state.update {
                    it.copy(
                        title = episode?.seriesTitle ?: episode?.title.orEmpty(),
                        subtitle = subtitle,
                        nextEpisode = if (index >= 0) episodes.getOrNull(index + 1) else null,
                    )
                }
            }
            else -> Unit
        }
    }

    private fun saveProgress(position: Long, duration: Long) {
        val item = target as? IptvVodTarget.Item ?: return
        if (request == null) return
        val values = meta
        appScope.launch {
            runCatching { repository.saveProgress(item.sourceId, item.itemId, position, duration, values) }
        }
    }

    /** The app left the screen (ON_STOP): pause and save the position. */
    fun onBackground() {
        if (backgrounded) return
        backgrounded = true
        resumeOnForeground = controller.playWhenReady
        controller.setPlaying(false)
        if (!_state.value.failed) saveProgress(controller.positionMs, controller.durationMs)
    }

    /** Back on screen (ON_START): play on if it was playing. */
    fun onForeground() {
        if (!backgrounded) return
        backgrounded = false
        if (resumeOnForeground) controller.setPlaying(true)
        resumeOnForeground = false
    }

    fun retry() {
        val t = target ?: return
        val r = request
        if (r == null) {
            open(t)
            return
        }
        _state.update { it.copy(loading = true, failed = false, errorCode = null) }
        controller.open(r.url, r.headers, isLive = false, startPositionMs = controller.positionMs)
    }

    fun playNext() {
        val next = _state.value.nextEpisode ?: return
        saveProgress(controller.positionMs, controller.durationMs)
        controller.stop()
        val t = target as? IptvVodTarget.Item ?: return
        open(IptvVodTarget.Item(t.sourceId, next.itemId))
    }

    fun dismissNextPrompt() {
        promptDismissed = true
        _state.update { it.copy(showNextPrompt = false) }
    }

    fun togglePlayPause() = controller.togglePlayPause()

    fun seekBy(deltaMs: Long) {
        val duration = controller.durationMs
        val target = controller.positionMs + deltaMs
        controller.seekTo(if (duration > 0) target.coerceAtMost(duration - 1_000) else target)
    }

    override fun onCleared() {
        // Last write with the final position, then let the player go.
        val position = controller.positionMs
        val duration = controller.durationMs
        if (_state.value.failed.not()) saveProgress(position, duration)
        controller.release()
        super.onCleared()
    }

    companion object {
        const val SAVE_EVERY_MS = 10_000L
        const val NEXT_PROMPT_MS = 30_000L
    }
}
