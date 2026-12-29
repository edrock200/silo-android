package org.siloserver.silo.common.iptv.player

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.siloserver.silo.common.iptv.IptvChannelRef
import org.siloserver.silo.common.iptv.IptvError
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvNowNext
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvResult
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.sync.IptvHttp

enum class IptvLiveStatus {
    LOADING, CONNECTING, PLAYING, RECONNECTING, FAILED, NO_CHANNEL,

    /** The channel's group is locked and the parental lock is on: nothing plays. */
    LOCKED,
}

/** What the live player screens draw (TV and phone). */
data class IptvLiveUiState(
    val status: IptvLiveStatus = IptvLiveStatus.LOADING,
    /** The zapping list (the profile's shown channels). */
    val channels: List<IptvShownChannel> = emptyList(),
    val currentIndex: Int = -1,
    val channel: IptvShownChannel? = null,
    /** Why the channel failed to open ([IptvLiveStatus.FAILED]), or null when the stream itself dropped. */
    val error: IptvError? = null,
    /** Media3 error code name of the last drop (shown small under "Couldn't play"). */
    val errorCode: String? = null,
    val isLive: Boolean = true,
    val canTimeShift: Boolean = false,
    val bannerVisible: Boolean = false,
    val pendingDigits: String = "",
    val pendingMatch: IptvShownChannel? = null,
    /** Epoch ms a catch-up seek is heading to (Left/Right presses being collected), or null. */
    val pendingSeekEpochMs: Long? = null,
    val isFavorite: Boolean = false,
)

/** One-off notices the screens show as a toast/snackbar (map to `fork_iptv_player_*`). */
sealed class IptvPlayerMessage {
    data class RecordingScheduled(val title: String) : IptvPlayerMessage()
    data class ReminderSet(val title: String) : IptvPlayerMessage()
    data class ReminderRemoved(val title: String) : IptvPlayerMessage()
    data class FavoriteChanged(val name: String, val added: Boolean) : IptvPlayerMessage()
    data class NoChannelNumbered(val digits: String) : IptvPlayerMessage()
    data object NoProgramme : IptvPlayerMessage()
    data object NoArchive : IptvPlayerMessage()
    data object ActionFailed : IptvPlayerMessage()
}

/**
 * The live player's brain, shared by the TV and phone screens: the channel
 * list, zapping ([LiveChannelZapper]), the tuned [IptvLiveSession], the
 * ExoPlayer ([IptvPlayerController]), reconnects, catch-up seeking, the
 * banner, now/next and the mini guide's actions. Screens call [start] once
 * with the route's arguments.
 */
class IptvLivePlayerViewModel(
    context: Context,
    private val repository: IptvRepository,
    http: IptvHttp,
) : ViewModel() {
    val controller = IptvPlayerController(context.applicationContext, http.client)
    private val backend = repository.asLiveBackend()
    private val probe = OkHttpStreamProbe(http.client)

    private val _state = MutableStateFlow(IptvLiveUiState())
    val state: StateFlow<IptvLiveUiState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<IptvPlayerMessage>(extraBufferCapacity = 8)
    val messages: SharedFlow<IptvPlayerMessage> = _messages.asSharedFlow()

    val nowNext = IptvNowNextCache(viewModelScope, { refs -> repository.nowNext(refs) })

    var zapper: LiveChannelZapper<IptvShownChannel>? = null
        private set
    var session: IptvLiveSession? = null
        private set

    private var started = false
    private var tuneJob: Job? = null
    private var recoverJob: Job? = null
    private var bannerJob: Job? = null
    private var seekJob: Job? = null
    private var recoverCycles = 0
    private var backgrounded = false
    private var resumeAtEpochMs: Long? = null

    init {
        viewModelScope.launch {
            controller.state.distinctUntilChangedBy { Triple(it.phase, it.failureSerial, it.isPlaying) }.collect { s ->
                when (s.phase) {
                    IptvPlaybackState.Phase.READY -> onPlaying()
                    IptvPlaybackState.Phase.FAILED -> onDropped(s.errorCode)
                    IptvPlaybackState.Phase.ENDED -> {
                        // An archive stream covers the time up to when it was opened: go on from
                        // there (live, once that is about now). A live one that ends dropped.
                        val at = archivePosition()
                        when {
                            at == null -> onDropped("ENDED")
                            // It ended without playing: the archive has nothing there.
                            controller.positionMs < MIN_ARCHIVE_PLAYED_MS -> goLive()
                            else -> seekToEpoch(at)
                        }
                    }
                    else -> Unit
                }
            }
        }
        // Keep the tuned channel's now/next current.
        viewModelScope.launch {
            while (true) {
                delay(30_000)
                _state.value.channel?.let { nowNext.load(listOf(it.ref)) }
            }
        }
    }

    /** Open the player on a channel (route arguments; [startAtEpochMs] `IptvRoutes.NONE`/null = live). Once. */
    fun start(sourceId: String, channelId: String, startAtEpochMs: Long?) {
        if (started) return
        started = true
        val at = startAtEpochMs?.takeIf { it != IptvRoutes.NONE && it > 0 }
        viewModelScope.launch {
            val shown = runCatching { repository.shownChannels() }.getOrDefault(emptyList())
            var index = shown.indexOfFirst { it.channel.sourceId == sourceId && it.channel.id == channelId }
            val list = if (index >= 0) {
                shown
            } else {
                // A hidden channel opened directly (reminder, search, recordings): play it, zap from it
                // into the list. A channel of a locked group is refused while the parental lock is on.
                val single = repository.channel(sourceId, channelId)
                if (single == null) {
                    _state.update { it.copy(status = IptvLiveStatus.NO_CHANNEL) }
                    return@launch
                }
                if (runCatching { repository.isChannelLocked(sourceId, channelId) }.getOrDefault(true)) {
                    IptvLog.i("locked channel refused")
                    _state.update { it.copy(status = IptvLiveStatus.LOCKED, channel = single) }
                    return@launch
                }
                index = 0
                listOf(single) + shown
            }
            zapper = LiveChannelZapper(
                channels = list,
                numberOf = { it.number },
                currentIndex = index,
                scope = viewModelScope,
                onZap = { i -> tune(list[i], null) },
            )
            viewModelScope.launch {
                zapper!!.state.collect { z ->
                    _state.update {
                        it.copy(
                            currentIndex = z.currentIndex,
                            pendingDigits = z.pendingDigits,
                            pendingMatch = zapper?.pendingMatch,
                        )
                    }
                }
            }
            _state.update { it.copy(channels = list, currentIndex = index) }
            tune(list[index], at)
        }
    }

    /**
     * Tune [channel], live or from [atEpochMs] in its archive. Always counts
     * as a zap (a channel that fails stays current, so the next zap starts from it).
     */
    private suspend fun tune(channel: IptvShownChannel, atEpochMs: Long?): Boolean {
        recoverJob?.cancel()
        seekJob?.cancel()
        recoverCycles = 0
        // The zapping list was built while locked groups showed; they may be locked again since.
        if (runCatching { repository.isChannelLocked(channel.channel.sourceId, channel.channel.id) }.getOrDefault(true)) {
            session = null
            controller.stop()
            _state.update { it.copy(channel = channel, status = IptvLiveStatus.LOCKED, error = null, errorCode = null) }
            return true
        }
        _state.update {
            it.copy(
                channel = channel,
                status = IptvLiveStatus.CONNECTING,
                error = null,
                errorCode = null,
                pendingSeekEpochMs = null,
                isLive = atEpochMs == null,
                canTimeShift = channel.channel.hasCatchup,
            )
        }
        showBanner()
        nowNext.load(listOf(channel.ref))
        viewModelScope.launch { _state.update { it.copy(isFavorite = runCatching { repository.isFavorite(channel.ref) }.getOrDefault(false)) } }
        var result = IptvLiveSession.open(backend, channel, probe, atEpochMs)
        if (result is IptvResult.Failed && atEpochMs != null && result.error is IptvError.Invalid) {
            _messages.tryEmit(IptvPlayerMessage.NoArchive)
            result = IptvLiveSession.open(backend, channel, probe, null)
        }
        if (_state.value.channel != channel) return true
        // The app went to the background while the channel opened: [onForeground] tunes it again.
        if (backgrounded) return true
        when (result) {
            is IptvResult.Failed -> {
                session = null
                controller.stop()
                IptvLog.w("channel not opened (${result.error.javaClass.simpleName})")
                _state.update { it.copy(status = IptvLiveStatus.FAILED, error = result.error) }
            }
            is IptvResult.Ok -> {
                val (s, point) = result.value
                session = s
                controller.open(point)
                _state.update { it.copy(isLive = point.isLive, canTimeShift = s.canTimeShift) }
            }
        }
        return true
    }

    private fun onPlaying() {
        session?.onPlaying()
        recoverCycles = 0
        recoverJob?.cancel()
        _state.update { it.copy(status = IptvLiveStatus.PLAYING, error = null, errorCode = null) }
    }

    private fun onDropped(code: String?) {
        if (backgrounded) return
        val s = session ?: return
        if (recoverJob?.isActive == true) return
        _state.update { it.copy(errorCode = code) }
        if (recoverCycles >= MAX_RECOVER_CYCLES) {
            _state.update { it.copy(status = IptvLiveStatus.FAILED) }
            return
        }
        recoverCycles++
        _state.update { it.copy(status = IptvLiveStatus.RECONNECTING) }
        val at = archivePosition()
        recoverJob = viewModelScope.launch {
            s.recover()
            if (session !== s) return@launch
            reopen(s, at)
        }
    }

    /** Where an archive stream is (epoch ms), or null when live plays. */
    private fun archivePosition(): Long? = session?.takeIf { !it.playing.isLive }?.positionEpochMs(controller.positionMs)

    /** Opens what plays again; an archive stream from [archiveAt], not from where it was first opened. */
    private suspend fun reopen(s: IptvLiveSession, archiveAt: Long?) {
        val point = archiveAt?.let { s.streamAt(it) } ?: s.playing
        if (session !== s) return
        controller.open(point)
        _state.update { it.copy(isLive = point.isLive) }
    }

    // ---- background ---------------------------------------------------------------

    /**
     * The app left the screen (ON_STOP): stop the stream and every reconnect,
     * remembering where a catch-up stream was. Nothing plays in the background.
     */
    fun onBackground() {
        if (backgrounded) return
        backgrounded = true
        recoverJob?.cancel()
        seekJob?.cancel()
        tuneJob?.cancel()
        bannerJob?.cancel()
        val s = session
        resumeAtEpochMs = s?.takeIf { !it.playing.isLive }?.positionEpochMs(controller.positionMs)
        controller.stop()
        IptvLog.i("live player stopped in the background")
    }

    /** Back on screen (ON_START): tune the channel again, live or at the catch-up point it was at. */
    fun onForeground() {
        if (!backgrounded) return
        backgrounded = false
        val at = resumeAtEpochMs
        resumeAtEpochMs = null
        val channel = _state.value.channel ?: return
        when (_state.value.status) {
            IptvLiveStatus.NO_CHANNEL, IptvLiveStatus.LOCKED, IptvLiveStatus.LOADING -> return
            else -> Unit
        }
        tuneJob?.cancel()
        tuneJob = viewModelScope.launch { tune(channel, at) }
    }

    /** Try again after a failure (same channel, same point). */
    fun retry() {
        val channel = _state.value.channel ?: return
        val s = session
        if (s == null) {
            tuneJob?.cancel()
            tuneJob = viewModelScope.launch { tune(channel, null) }
            return
        }
        recoverJob?.cancel()
        recoverCycles = 0
        _state.update { it.copy(status = IptvLiveStatus.CONNECTING, error = null) }
        val at = archivePosition()
        recoverJob = viewModelScope.launch { reopen(s, at) }
    }

    // ---- zapping ------------------------------------------------------------------

    fun zap(delta: Int) {
        val z = zapper ?: return
        viewModelScope.launch { z.step(delta) }
    }

    fun tuneIndex(index: Int) {
        val z = zapper ?: return
        viewModelScope.launch { z.tuneIndex(index) }
    }

    fun tuneChannel(channel: IptvShownChannel) {
        val i = _state.value.channels.indexOfFirst { it.ref == channel.ref }
        if (i >= 0) tuneIndex(i)
    }

    fun recall() {
        val z = zapper ?: return
        viewModelScope.launch { z.recall() }
    }

    fun digit(d: Int) {
        val z = zapper ?: return
        viewModelScope.launch { handleTarget(z.digit(d)) }
    }

    /** OK while digits are pending. Returns whether there was an entry to commit. */
    fun commitDigits(): Boolean {
        val z = zapper ?: return false
        if (z.pendingDigits.isEmpty()) return false
        viewModelScope.launch { handleTarget(z.commit()) }
        return true
    }

    fun cancelDigits() {
        zapper?.cancelEntry()
    }

    private fun handleTarget(target: ZapTarget?) {
        if (target is ZapTarget.NoMatch) _messages.tryEmit(IptvPlayerMessage.NoChannelNumbered(target.digits))
    }

    // ---- banner -------------------------------------------------------------------

    fun showBanner(durationMs: Long = BANNER_MS) {
        bannerJob?.cancel()
        _state.update { it.copy(bannerVisible = true) }
        bannerJob = viewModelScope.launch {
            delay(durationMs)
            _state.update { it.copy(bannerVisible = false) }
        }
    }

    fun hideBanner() {
        bannerJob?.cancel()
        _state.update { it.copy(bannerVisible = false) }
    }

    fun toggleBanner() = if (_state.value.bannerVisible) hideBanner() else showBanner()

    // ---- time shift ---------------------------------------------------------------

    /** Where playback is in the archive window, or null on a channel without catch-up. */
    fun timeline(): IptvLiveTimeline? = session?.timeline(controller.positionMs)?.let { t ->
        _state.value.pendingSeekEpochMs?.let { t.copy(positionEpochMs = it) } ?: t
    }

    /** Collect a relative seek (Left/Right, skip buttons); applied after a short pause. */
    fun seekBy(deltaMs: Long) {
        val s = session ?: return
        val window = s.window() ?: return
        val base = _state.value.pendingSeekEpochMs ?: s.positionEpochMs(controller.positionMs)
        val target = (base + deltaMs).coerceIn(window.startEpochMs, window.endEpochMs)
        _state.update { it.copy(pendingSeekEpochMs = target) }
        seekJob?.cancel()
        seekJob = viewModelScope.launch {
            delay(SEEK_SETTLE_MS)
            seekToEpoch(target)
        }
    }

    /** Seek to a fraction (0..1) of the archive window (phone seek bar). */
    fun seekToFraction(fraction: Float) {
        val window = session?.window() ?: return
        val target = window.startEpochMs + ((window.endEpochMs - window.startEpochMs) * fraction.coerceIn(0f, 1f)).toLong()
        seekJob?.cancel()
        viewModelScope.launch { seekToEpoch(target) }
    }

    fun seekToEpoch(epochMs: Long) {
        val s = session ?: return
        seekJob?.cancel()
        seekJob = viewModelScope.launch {
            val playing = s.playing
            val start = playing.startedAtEpochMs
            val duration = controller.durationMs
            // Inside the archive stream already open: an ordinary seek.
            if (!playing.isLive && start != null && duration > 0 && epochMs >= start && epochMs <= start + duration - 5_000 &&
                !s.isLiveEdge(epochMs)
            ) {
                controller.seekTo(epochMs - start)
                _state.update { it.copy(pendingSeekEpochMs = null) }
                return@launch
            }
            val point = s.streamAt(epochMs)
            if (session !== s) return@launch
            _state.update { it.copy(pendingSeekEpochMs = null) }
            if (point == null) {
                _messages.tryEmit(IptvPlayerMessage.NoArchive)
                return@launch
            }
            recoverCycles = 0
            controller.open(point)
            _state.update { it.copy(isLive = point.isLive) }
        }
    }

    fun goLive() {
        val s = session ?: return
        if (s.playing.isLive && _state.value.pendingSeekEpochMs == null) return
        seekToEpoch(System.currentTimeMillis())
    }

    /** Whether "watch from start" can restart the programme on now. */
    fun canWatchFromStart(): Boolean {
        val s = session ?: return false
        return s.watchFromStartEpochMs(nowNext[s.ref]?.now) != null
    }

    fun watchFromStart() {
        val s = session ?: return
        val start = s.watchFromStartEpochMs(nowNext[s.ref]?.now)
        if (start == null) {
            _messages.tryEmit(IptvPlayerMessage.NoArchive)
            return
        }
        IptvLog.i("watch from start")
        seekToEpoch(start)
    }

    fun togglePlayPause() = controller.togglePlayPause()

    // ---- mini guide actions -------------------------------------------------------

    /** Record the programme on now on [channel] (default: the tuned one) on this device. */
    fun recordNow(channel: IptvShownChannel? = _state.value.channel) {
        val ch = channel ?: return
        val programme = nowNext[ch.ref]?.now ?: run {
            _messages.tryEmit(IptvPlayerMessage.NoProgramme)
            return
        }
        viewModelScope.launch {
            runCatching { repository.scheduleRecording(ch.channel.sourceId, ch.channel.id, programme, ch.channel.name) }
                .onSuccess { _messages.tryEmit(IptvPlayerMessage.RecordingScheduled(programme.title)) }
                .onFailure { _messages.tryEmit(IptvPlayerMessage.ActionFailed) }
        }
    }

    /** Toggle a reminder for the next programme on [channel] (default: the tuned one). */
    fun remindNext(channel: IptvShownChannel? = _state.value.channel) {
        val ch = channel ?: return
        val programme = nowNext[ch.ref]?.next ?: run {
            _messages.tryEmit(IptvPlayerMessage.NoProgramme)
            return
        }
        viewModelScope.launch {
            runCatching { repository.toggleReminder(ch.channel.sourceId, ch.channel.id, programme, ch.channel.name) }
                .onSuccess { on ->
                    _messages.tryEmit(if (on) IptvPlayerMessage.ReminderSet(programme.title) else IptvPlayerMessage.ReminderRemoved(programme.title))
                }
                .onFailure { _messages.tryEmit(IptvPlayerMessage.ActionFailed) }
        }
    }

    fun toggleFavorite() {
        val ch = _state.value.channel ?: return
        viewModelScope.launch {
            runCatching { repository.toggleFavorite(ch.ref) }.onSuccess { added ->
                _state.update { it.copy(isFavorite = added) }
                _messages.tryEmit(IptvPlayerMessage.FavoriteChanged(ch.channel.name, added))
            }
        }
    }

    /** Stop playback before handing the channel to the multiview (the route to open). */
    fun handOffToMultiview(): String? {
        val ch = _state.value.channel ?: return null
        recoverJob?.cancel()
        controller.stop()
        return IptvRoutes.multiview(ch.channel.sourceId, ch.channel.id)
    }

    fun loadNowNext(refs: List<IptvChannelRef>) = nowNext.load(refs)

    fun nowNextOf(ref: IptvChannelRef): IptvNowNext? = nowNext[ref]

    override fun onCleared() {
        recoverJob?.cancel()
        controller.release()
        super.onCleared()
    }

    companion object {
        const val BANNER_MS = 4_000L
        const val SEEK_STEP_MS = 30_000L
        private const val SEEK_SETTLE_MS = 800L

        /** Reconnect rounds (each 1, 2, 4, 8, 15 s) before the screen shows "Try again". */
        const val MAX_RECOVER_CYCLES = 3
        /** An archive stream that ends before this played nothing. */
        const val MIN_ARCHIVE_PLAYED_MS = 5_000L
    }
}
