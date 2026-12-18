package org.siloserver.silo.common.iptv.player.multiview

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvShownChannel

/** How many channels the multiview shows at once. */
enum class MultiviewLayout(val tiles: Int) { TWO(2), FOUR(4) }

enum class MultiviewDirection { UP, DOWN, LEFT, RIGHT }

enum class MultiviewTileStatus { EMPTY, LOADING, PLAYING, RECONNECTING, FAILED }

/** What a box plays: the stream address (never logged) and its headers. */
data class MultiviewStream(val url: String, val headers: Map<String, String>)

/** One box as the screen draws it. */
data class MultiviewTileState(
    val channel: IptvShownChannel? = null,
    val status: MultiviewTileStatus = MultiviewTileStatus.EMPTY,
    /** The backend player id (draw `backend.playerOf(id)`), or null. */
    val playerId: Int? = null,
    /** Display width / height of the video, once known. */
    val aspectRatio: Float = 16f / 9f,
)

data class MultiviewState(
    val layout: MultiviewLayout,
    val tiles: List<MultiviewTileState>,
    val focusedIndex: Int,
) {
    /** The box whose sound plays, or null when the focused box is empty. */
    val audioIndex: Int? get() = focusedIndex.takeIf { tiles.getOrNull(it)?.channel != null }
}

/**
 * The IPTV multiview (port of Plezilo's `MultiviewController`): two or four
 * live channels at once. The box with focus plays its sound, the others run
 * at volume 0. Each box has its own player ([MultiviewBackend]); a box that
 * drops reconnects on its own with back-off (2, 4, 8, 15 s) and gives up after
 * [MAX_FAILURES] tries in a row ([retry] starts it again).
 *
 * Use from the main thread ([scope] on the main dispatcher in the app).
 */
class MultiviewController(
    val backend: MultiviewBackend,
    private val resolve: suspend (IptvShownChannel) -> MultiviewStream?,
    private val scope: CoroutineScope,
    startLayout: MultiviewLayout = MultiviewLayout.FOUR,
    initial: List<IptvShownChannel?> = emptyList(),
    private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
) {
    private class Tile {
        var channel: IptvShownChannel? = null
        var status = MultiviewTileStatus.EMPTY
        var backendId: Int? = null
        var aspectRatio = 16f / 9f
        var generation = 0
        var failures = 0
        var retry: Job? = null
    }

    private val tiles = List(MAX_TILES) { Tile() }
    private var layout = startLayout
    private var focused = 0
    private var closed = false
    private var paused = false
    private val eventsJob: Job

    private val _state = MutableStateFlow(snapshot())
    val state: StateFlow<MultiviewState> = _state.asStateFlow()

    init {
        initial.take(MAX_TILES).forEachIndexed { i, c -> tiles[i].channel = c }
        _state.value = snapshot()
        eventsJob = scope.launch { backend.events.collect(::onEvent) }
    }

    val focusedIndex: Int get() = focused
    val audioIndex: Int? get() = focused.takeIf { tiles[it].channel != null }

    private fun snapshot() = MultiviewState(
        layout = layout,
        tiles = tiles.take(layout.tiles).map { MultiviewTileState(it.channel, it.status, it.backendId, it.aspectRatio) },
        focusedIndex = focused,
    )

    private fun publish() {
        _state.value = snapshot()
    }

    /** Start every box that has a channel. */
    suspend fun start() {
        val work = (0 until layout.tiles).filter { tiles[it].channel != null }.map { i -> scope.async { play(i) } }
        work.awaitAll()
    }

    /** Move focus (and the sound) to [index]. */
    fun focus(index: Int) {
        if (index < 0 || index >= layout.tiles || index == focused) return
        focused = index
        applyVolumes()
        publish()
    }

    /** Move focus to the neighbour in [direction]; false at an edge. */
    fun move(direction: MultiviewDirection): Boolean {
        val next = neighbour(layout, focused, direction) ?: return false
        focus(next)
        return true
    }

    /** Put [channel] in box [index] (it takes focus and the sound). */
    suspend fun setChannel(index: Int, channel: IptvShownChannel) {
        if (index < 0 || index >= layout.tiles) return
        tiles[index].channel = channel
        tiles[index].failures = 0
        focused = index
        applyVolumes()
        publish()
        play(index)
    }

    /** Empty box [index]. */
    suspend fun clear(index: Int) {
        val tile = tiles.getOrNull(index) ?: return
        tile.channel = null
        release(tile)
        tile.status = MultiviewTileStatus.EMPTY
        applyVolumes()
        publish()
    }

    /**
     * Switch between two and four boxes. Going to two keeps the first two
     * channels and stops the others; going back to four restarts the channels
     * still assigned to boxes 3 and 4.
     */
    suspend fun setLayout(next: MultiviewLayout) {
        if (next == layout) return
        val previous = layout
        layout = next
        if (focused >= next.tiles) focused = 0
        val size = maxVideoSize(next)
        val work = ArrayList<suspend () -> Unit>()
        for (i in 0 until MAX_TILES) {
            val tile = tiles[i]
            when {
                i >= next.tiles -> work += {
                    release(tile)
                    tile.status = if (tile.channel == null) MultiviewTileStatus.EMPTY else MultiviewTileStatus.LOADING
                }
                i >= previous.tiles -> if (tile.channel != null) work += { play(i) }
                else -> tile.backendId?.let { id -> work += { runCatching { backend.setMaxVideoSize(id, size.first, size.second) } } }
            }
        }
        IptvLog.i("multiview layout ${next.tiles}")
        applyVolumes()
        publish()
        work.map { scope.async { it() } }.awaitAll()
        publish()
    }

    private suspend fun play(index: Int) {
        val tile = tiles[index]
        val channel = tile.channel ?: return
        if (closed || paused) return
        tile.retry?.cancel()
        val generation = ++tile.generation
        tile.status = if (tile.failures > 0) MultiviewTileStatus.RECONNECTING else MultiviewTileStatus.LOADING
        publish()
        try {
            val stream = resolve(channel)
            if (!current(tile, generation)) return
            if (stream == null) {
                IptvLog.w("multiview tile ${index + 1}: channel has no stream")
                tile.status = MultiviewTileStatus.FAILED
                publish()
                return
            }
            var id = tile.backendId
            if (id == null) {
                val size = maxVideoSize(layout)
                val created = backend.create(size.first, size.second)
                if (!current(tile, generation) || index >= layout.tiles) {
                    runCatching { backend.dispose(created) }
                    return
                }
                id = created
                tile.backendId = id
            }
            backend.setVolume(id, if (index == audioIndex) 1f else 0f)
            backend.open(id, stream.url, stream.headers)
            IptvLog.i("multiview tile ${index + 1} of ${layout.tiles} tuned")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!current(tile, generation)) return
            IptvLog.w("multiview tile ${index + 1} not started (${e.javaClass.simpleName})")
            scheduleRetry(index)
        }
        publish()
    }

    private fun current(tile: Tile, generation: Int) = !closed && !paused && tile.generation == generation

    /** Whether [pause] stopped the boxes (the app is in the background). */
    val isPaused: Boolean get() = paused

    /**
     * The app went to the background: stop every box and its reconnects and
     * release the players (no stream, no wake lock). The channels stay
     * assigned; [resume] starts them again.
     */
    suspend fun pause() {
        if (closed || paused) return
        paused = true
        for (tile in tiles) {
            release(tile)
            if (tile.channel != null) tile.status = MultiviewTileStatus.LOADING
        }
        IptvLog.i("multiview paused in the background")
        publish()
    }

    /** Back in the foreground: start every box that has a channel again. */
    suspend fun resume() {
        if (closed || !paused) return
        paused = false
        for (tile in tiles) tile.failures = 0
        start()
        publish()
    }

    private fun scheduleRetry(index: Int) {
        val tile = tiles[index]
        tile.failures++
        if (tile.failures >= MAX_FAILURES) {
            tile.status = MultiviewTileStatus.FAILED
            IptvLog.w("multiview tile ${index + 1} gave up after ${tile.failures} attempts")
            publish()
            return
        }
        tile.status = MultiviewTileStatus.RECONNECTING
        val wait = retryDelaysMs[(tile.failures - 1).coerceIn(0, retryDelaysMs.size - 1)]
        tile.retry?.cancel()
        tile.retry = scope.launch {
            delay(wait)
            if (index < layout.tiles) play(index)
        }
        publish()
    }

    /** Retry a box that gave up. */
    suspend fun retry(index: Int) {
        tiles[index].failures = 0
        play(index)
    }

    private fun onEvent(event: MultiviewTileEvent) {
        val index = tiles.indexOfFirst { it.backendId == event.id }
        if (index < 0 || closed) return
        val tile = tiles[index]
        when (event.kind) {
            MultiviewTileEventKind.BUFFERING -> if (tile.status == MultiviewTileStatus.PLAYING) tile.status = MultiviewTileStatus.LOADING
            MultiviewTileEventKind.PLAYING -> {
                tile.status = MultiviewTileStatus.PLAYING
                tile.failures = 0
            }
            MultiviewTileEventKind.SIZE -> {
                val w = event.width ?: 0
                val h = event.height ?: 0
                if (w > 0 && h > 0) tile.aspectRatio = w.toFloat() / h
            }
            MultiviewTileEventKind.ENDED, MultiviewTileEventKind.ERROR -> {
                // A live stream that ends has dropped.
                IptvLog.w("multiview tile ${index + 1} dropped ${event.code ?: event.kind.name.lowercase()}")
                tile.generation++
                scheduleRetry(index)
                return
            }
        }
        publish()
    }

    private fun applyVolumes() {
        val audio = audioIndex
        for (i in 0 until MAX_TILES) {
            val id = tiles[i].backendId ?: continue
            scope.launch { runCatching { backend.setVolume(id, if (i == audio) 1f else 0f) } }
        }
    }

    private suspend fun release(tile: Tile) {
        tile.generation++
        tile.retry?.cancel()
        val id = tile.backendId
        tile.backendId = null
        tile.aspectRatio = 16f / 9f
        if (id != null) runCatching { backend.dispose(id) }
    }

    /** Stop every box and release the players. */
    suspend fun close() {
        if (closed) return
        closed = true
        eventsJob.cancel()
        for (tile in tiles) {
            tile.retry?.cancel()
            tile.generation++
            tile.backendId = null
        }
        runCatching { backend.disposeAll() }
        publish()
    }

    companion object {
        const val MAX_TILES = 4

        /** Boxes that failed this many times in a row stop retrying and say so. */
        const val MAX_FAILURES = 8

        val DEFAULT_RETRY_DELAYS_MS = listOf(2_000L, 4_000L, 8_000L, 15_000L)

        /** The box reached from [index] by moving in [direction], or null at an edge. Two boxes sit side by side; four make a 2×2 grid. */
        fun neighbour(layout: MultiviewLayout, index: Int, direction: MultiviewDirection): Int? = when (layout) {
            MultiviewLayout.TWO -> when (direction) {
                MultiviewDirection.LEFT -> if (index == 1) 0 else null
                MultiviewDirection.RIGHT -> if (index == 0) 1 else null
                else -> null
            }
            MultiviewLayout.FOUR -> {
                val row = index / 2
                val col = index % 2
                when (direction) {
                    MultiviewDirection.LEFT -> if (col == 1) index - 1 else null
                    MultiviewDirection.RIGHT -> if (col == 0) index + 1 else null
                    MultiviewDirection.UP -> if (row == 1) index - 2 else null
                    MultiviewDirection.DOWN -> if (row == 0) index + 2 else null
                }
            }
        }

        /** The largest picture worth decoding in one box (adaptive streams pick a variant no bigger). */
        fun maxVideoSize(layout: MultiviewLayout): Pair<Int, Int> = when (layout) {
            MultiviewLayout.TWO -> 1920 to 1080
            MultiviewLayout.FOUR -> 1280 to 720
        }
    }
}
