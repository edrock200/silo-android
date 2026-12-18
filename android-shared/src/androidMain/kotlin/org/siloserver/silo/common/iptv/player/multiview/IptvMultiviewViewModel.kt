package org.siloserver.silo.common.iptv.player.multiview

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvResult
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.player.IptvNowNextCache
import org.siloserver.silo.common.iptv.sync.IptvHttp

/**
 * The multiview screen's state, shared by TV and phone: the channel list for
 * the box picker, the [MultiviewController] and its ExoPlayer backend.
 */
class IptvMultiviewViewModel(
    context: Context,
    private val repository: IptvRepository,
    http: IptvHttp,
    /** Outlives the screen: the players are released here after the screen closed. */
    private val appScope: CoroutineScope,
) : ViewModel() {
    val backend = ExoMultiviewBackend(context.applicationContext, http.client)
    val controller = MultiviewController(
        backend = backend,
        resolve = { channel ->
            when (val r = repository.liveStream(channel.channel.sourceId, channel.channel.id, recordRecent = false)) {
                is IptvResult.Ok -> MultiviewStream(r.value.url, r.value.headers)
                is IptvResult.Failed -> null
            }
        },
        scope = viewModelScope,
    )
    val state: StateFlow<MultiviewState> get() = controller.state

    private val _channels = MutableStateFlow<List<IptvShownChannel>>(emptyList())
    val channels: StateFlow<List<IptvShownChannel>> = _channels.asStateFlow()

    val nowNext = IptvNowNextCache(viewModelScope, { refs -> repository.nowNext(refs) })
    private var started = false

    /** Route arguments: the first box's channel, if any. Once. */
    fun start(sourceId: String?, channelId: String?) {
        if (started) return
        started = true
        IptvLog.i("multiview opened")
        viewModelScope.launch {
            val list = runCatching { repository.shownChannels() }.getOrDefault(emptyList())
            _channels.value = list
            if (sourceId != null && channelId != null) {
                // A channel of a locked group (opened directly) stays out while the parental lock is on.
                val first = list.firstOrNull { it.channel.sourceId == sourceId && it.channel.id == channelId }
                    ?: repository.channel(sourceId, channelId)
                        ?.takeUnless { runCatching { repository.isChannelLocked(sourceId, channelId) }.getOrDefault(true) }
                if (first != null) controller.setChannel(0, first)
            }
        }
    }

    fun focus(index: Int) = controller.focus(index)
    fun move(direction: MultiviewDirection): Boolean = controller.move(direction)

    fun pick(index: Int, channel: IptvShownChannel) {
        viewModelScope.launch { controller.setChannel(index, channel) }
    }

    fun remove(index: Int) {
        viewModelScope.launch { controller.clear(index) }
    }

    fun retry(index: Int) {
        viewModelScope.launch { controller.retry(index) }
    }

    fun toggleLayout() {
        val next = if (state.value.layout == MultiviewLayout.FOUR) MultiviewLayout.TWO else MultiviewLayout.FOUR
        viewModelScope.launch { controller.setLayout(next) }
    }

    /** Channel ± in box [index] (default: the focused one), wrapping around the list. */
    fun step(delta: Int, index: Int = state.value.focusedIndex) {
        val list = _channels.value
        if (list.isEmpty()) return
        val current = state.value.tiles.getOrNull(index)?.channel
        val at = current?.let { c -> list.indexOfFirst { it.ref == c.ref } } ?: -1
        val next = if (at < 0) (if (delta > 0) 0 else list.size - 1) else Math.floorMod(at + delta, list.size)
        pick(index, list[next])
    }

    /** The app left the screen (ON_STOP): stop every box and its reconnects. */
    fun onBackground() {
        viewModelScope.launch { controller.pause() }
    }

    /** Back on screen (ON_START): start the boxes again. */
    fun onForeground() {
        viewModelScope.launch { controller.resume() }
    }

    override fun onCleared() {
        val c = controller
        // The players must be released on the main thread even though viewModelScope is gone.
        appScope.launch(Dispatchers.Main.immediate) { c.close() }
        super.onCleared()
    }
}
