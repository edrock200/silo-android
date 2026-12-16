package org.siloserver.silo.common.iptv.player.multiview

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.iptv.IptvChannel
import org.siloserver.silo.common.iptv.IptvShownChannel

/** Port of Plezilo's `multiview_test.dart` (controller part). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MultiviewControllerTest {
    private class FakeBackend : MultiviewBackend {
        val flow = MutableSharedFlow<MultiviewTileEvent>(extraBufferCapacity = 16)
        val volumes = HashMap<Int, Float>()
        val opened = HashMap<Int, String>()
        val maxSizes = HashMap<Int, Pair<Int, Int>>()
        val live = LinkedHashSet<Int>()
        var next = 1
        var failOpen = false
        var disposedAll = false

        override val events = flow
        override suspend fun create(maxWidth: Int, maxHeight: Int): Int {
            val id = next++
            live += id
            maxSizes[id] = maxWidth to maxHeight
            return id
        }

        override suspend fun open(id: Int, url: String, headers: Map<String, String>) {
            if (failOpen) throw IllegalStateException("MULTIVIEW")
            opened[id] = url
        }

        override suspend fun stop(id: Int) = Unit
        override suspend fun setVolume(id: Int, volume: Float) {
            volumes[id] = volume
        }

        override suspend fun setMaxVideoSize(id: Int, width: Int, height: Int) {
            maxSizes[id] = width to height
        }

        override suspend fun dispose(id: Int) {
            live -= id
            volumes -= id
        }

        override suspend fun disposeAll() {
            disposedAll = true
            live.clear()
        }

        fun idOf(key: String): Int = opened.entries.first { it.value.endsWith("/$key.ts") }.key
    }

    private fun channel(key: String) = IptvShownChannel(IptvChannel(sourceId = "s", id = key, name = "Channel $key", sortIndex = 0), key)

    private val resolve: suspend (IptvShownChannel) -> MultiviewStream? = { MultiviewStream("http://iptv.example/${it.channel.id}.ts", emptyMap()) }

    private fun TestScope.controller(
        backend: FakeBackend,
        initial: List<IptvShownChannel?> = emptyList(),
        resolver: suspend (IptvShownChannel) -> MultiviewStream? = resolve,
    ) = MultiviewController(backend, resolver, backgroundScope, initial = initial, retryDelaysMs = listOf(1L))

    @Test
    fun neighbours() {
        assertEquals(1, MultiviewController.neighbour(MultiviewLayout.TWO, 0, MultiviewDirection.RIGHT))
        assertEquals(0, MultiviewController.neighbour(MultiviewLayout.TWO, 1, MultiviewDirection.LEFT))
        assertNull(MultiviewController.neighbour(MultiviewLayout.TWO, 0, MultiviewDirection.LEFT))
        assertNull(MultiviewController.neighbour(MultiviewLayout.TWO, 0, MultiviewDirection.DOWN))
        assertEquals(1, MultiviewController.neighbour(MultiviewLayout.FOUR, 0, MultiviewDirection.RIGHT))
        assertEquals(2, MultiviewController.neighbour(MultiviewLayout.FOUR, 0, MultiviewDirection.DOWN))
        assertEquals(1, MultiviewController.neighbour(MultiviewLayout.FOUR, 3, MultiviewDirection.UP))
        assertEquals(2, MultiviewController.neighbour(MultiviewLayout.FOUR, 3, MultiviewDirection.LEFT))
        assertNull(MultiviewController.neighbour(MultiviewLayout.FOUR, 1, MultiviewDirection.RIGHT))
        assertNull(MultiviewController.neighbour(MultiviewLayout.FOUR, 0, MultiviewDirection.UP))
    }

    @Test
    fun onlyTheFocusedBoxPlaysSoundAndTheSoundFollowsFocus() = runTest {
        val backend = FakeBackend()
        val c = controller(backend, listOf(channel("a"), channel("b")))
        c.start()
        val a = backend.idOf("a")
        val b = backend.idOf("b")
        assertEquals(0, c.audioIndex)
        assertEquals(1f, backend.volumes[a])
        assertEquals(0f, backend.volumes[b])

        c.focus(1)
        runCurrent()
        assertEquals(1, c.audioIndex)
        assertEquals(0f, backend.volumes[a])
        assertEquals(1f, backend.volumes[b])

        // An empty box with focus leaves every box silent.
        c.focus(3)
        runCurrent()
        assertNull(c.audioIndex)
        assertTrue(backend.volumes.values.all { it == 0f })
        c.close()
    }

    @Test
    fun choosingAChannelPutsItInTheBoxAndGivesItTheSound() = runTest {
        val backend = FakeBackend()
        val c = controller(backend)
        c.setChannel(2, channel("c"))
        assertEquals(2, c.focusedIndex)
        assertNotNull(c.state.value.tiles[2].playerId)
        assertEquals(1f, backend.volumes[backend.idOf("c")])
        c.close()
        assertTrue(backend.disposedAll)
    }

    @Test
    fun changingTheChannelOfABoxReusesItsPlayer() = runTest {
        val backend = FakeBackend()
        val c = controller(backend, listOf(channel("a")))
        c.start()
        val id = backend.idOf("a")
        c.setChannel(0, channel("b"))
        assertTrue(backend.opened[id]!!.endsWith("/b.ts"))
        assertEquals(setOf(id), backend.live)
        c.close()
    }

    @Test
    fun twoBoxesStopTheThirdAndFourthAndFourRestartsThem() = runTest {
        val backend = FakeBackend()
        val c = controller(backend, listOf(channel("a"), channel("b"), channel("c"), channel("d")))
        c.start()
        assertEquals(4, backend.live.size)
        c.focus(3)
        c.setLayout(MultiviewLayout.TWO)
        assertEquals(2, backend.live.size)
        assertEquals(0, c.focusedIndex)
        assertEquals(2, c.state.value.tiles.size)
        assertEquals(1920 to 1080, backend.maxSizes[backend.idOf("a")])
        c.setLayout(MultiviewLayout.FOUR)
        assertEquals(4, backend.live.size)
        assertEquals("d", c.state.value.tiles[3].channel?.channel?.id)
        assertEquals(1280 to 720, backend.maxSizes[backend.idOf("d")])
        c.close()
    }

    @Test
    fun pauseInTheBackgroundStopsEveryBoxAndItsReconnectsAndResumeRestartsThem() = runTest {
        val backend = FakeBackend()
        val c = controller(backend, listOf(channel("a"), channel("b")))
        c.start()
        runCurrent()
        val a = backend.idOf("a")
        // A box is reconnecting when the app goes to the background.
        backend.flow.emit(MultiviewTileEvent(a, MultiviewTileEventKind.ERROR, code = "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"))
        runCurrent()
        c.pause()
        assertTrue(c.isPaused)
        assertTrue(backend.live.isEmpty(), "every player released")
        backend.opened.clear()
        advanceTimeBy(100); runCurrent()
        assertTrue(backend.opened.isEmpty(), "no reconnect runs in the background")
        assertEquals(listOf("a", "b"), c.state.value.tiles.take(2).map { it.channel?.channel?.id }, "the channels stay assigned")

        c.resume()
        runCurrent()
        assertEquals(2, backend.live.size)
        assertTrue(backend.opened.values.any { it.endsWith("/a.ts") } && backend.opened.values.any { it.endsWith("/b.ts") })
        assertEquals(1f, backend.volumes[backend.idOf("a")], "the focused box has the sound again")
        c.close()
    }

    @Test
    fun aDroppedBoxReconnectsWithBackOff() = runTest {
        val backend = FakeBackend()
        val c = controller(backend, listOf(channel("a")))
        c.start()
        runCurrent()
        val id = backend.idOf("a")
        backend.flow.emit(MultiviewTileEvent(id, MultiviewTileEventKind.PLAYING))
        runCurrent()
        assertEquals(MultiviewTileStatus.PLAYING, c.state.value.tiles[0].status)
        backend.opened.clear()
        backend.flow.emit(MultiviewTileEvent(id, MultiviewTileEventKind.ERROR, code = "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"))
        runCurrent()
        assertEquals(MultiviewTileStatus.RECONNECTING, c.state.value.tiles[0].status)
        advanceTimeBy(5); runCurrent()
        assertTrue(backend.opened[id]!!.endsWith("/a.ts"))
        c.close()
    }

    @Test
    fun aBoxThatKeepsFailingGivesUpAndSaysSo() = runTest {
        val backend = FakeBackend()
        backend.failOpen = true
        val c = controller(backend, listOf(channel("a")))
        c.start()
        advanceTimeBy(100); runCurrent()
        assertEquals(MultiviewTileStatus.FAILED, c.state.value.tiles[0].status)
        backend.failOpen = false
        c.retry(0)
        assertNotEquals(MultiviewTileStatus.FAILED, c.state.value.tiles[0].status)
        c.close()
    }

    @Test
    fun aChannelWithoutAStreamFailsAtOnce() = runTest {
        val backend = FakeBackend()
        val c = controller(backend, listOf(channel("a")), resolver = { null })
        c.start()
        assertEquals(MultiviewTileStatus.FAILED, c.state.value.tiles[0].status)
        c.close()
    }

    @Test
    fun theVideoSizeSetsTheBoxAspectRatio() = runTest {
        val backend = FakeBackend()
        val c = controller(backend, listOf(channel("a")))
        c.start()
        runCurrent()
        backend.flow.emit(MultiviewTileEvent(backend.idOf("a"), MultiviewTileEventKind.SIZE, width = 720, height = 576))
        runCurrent()
        assertEquals(1.25f, c.state.value.tiles[0].aspectRatio, 0.001f)
        c.close()
    }

    @Test
    fun clearingABoxReleasesItsPlayer() = runTest {
        val backend = FakeBackend()
        val c = controller(backend, listOf(channel("a"), channel("b")))
        c.start()
        c.clear(1)
        assertEquals(1, backend.live.size)
        assertEquals(MultiviewTileStatus.EMPTY, c.state.value.tiles[1].status)
        assertNull(c.state.value.tiles[1].channel)
        c.close()
    }
}
