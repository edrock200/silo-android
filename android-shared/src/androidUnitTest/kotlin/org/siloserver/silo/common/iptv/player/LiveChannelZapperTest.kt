package org.siloserver.silo.common.iptv.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** Port of Plezilo's zapper behaviour: queued zaps, number entry, last-channel recall. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveChannelZapperTest {
    private data class Ch(val number: String?)

    private val channels = listOf(Ch("1"), Ch("2"), Ch("5"), Ch("12"), Ch("101"), Ch(null))

    private fun TestScope.zapper(
        start: Int = 0,
        tuned: MutableList<Int> = mutableListOf(),
        onZap: suspend (Int) -> Boolean = { tuned += it; true },
    ) = LiveChannelZapper(channels, { it.number }, start, backgroundScope, onZap)

    @Test
    fun stepWrapsAroundTheList() = runTest {
        val tuned = mutableListOf<Int>()
        val z = zapper(start = 0, tuned = tuned)
        assertTrue(z.step(-1))
        assertEquals(5, z.currentIndex)
        assertEquals(0, z.previousIndex)
        assertTrue(z.step(1))
        assertEquals(0, z.currentIndex)
        assertEquals(listOf(5, 0), tuned)
    }

    @Test
    fun quickPressesQueueAndEachStartsFromTheLastTune() = runTest {
        val gate = CompletableDeferred<Unit>()
        val tuned = mutableListOf<Int>()
        val z = zapper(start = 0) { tuned += it; gate.await(); true }
        launch { z.step(1) }
        launch { z.step(1) }
        launch { z.step(1) }
        runCurrent()
        assertEquals(listOf(1), tuned)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(1, 2, 3), tuned)
        assertEquals(3, z.currentIndex)
    }

    @Test
    fun aRefusedZapKeepsTheChannel() = runTest {
        val z = zapper(start = 2) { false }
        assertFalse(z.step(1))
        assertEquals(2, z.currentIndex)
        assertNull(z.previousIndex)
    }

    @Test
    fun digitsCommitAfterTheTimeoutOnTheExactNumber() = runTest {
        val tuned = mutableListOf<Int>()
        val z = zapper(tuned = tuned)
        assertNull(z.digit(1))
        assertNull(z.digit(2))
        assertEquals("12", z.pendingDigits)
        assertEquals(Ch("12"), z.pendingMatch)
        advanceTimeBy(1_700)
        runCurrent()
        assertEquals(emptyList(), tuned)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(listOf(3), tuned)
        assertEquals("", z.pendingDigits)
    }

    @Test
    fun okCommitsAtOnceAndLeadingZerosAreIgnored() = runTest {
        val tuned = mutableListOf<Int>()
        val z = zapper(tuned = tuned)
        z.digit(0)
        z.digit(5)
        assertEquals(ZapTarget.ToIndex(2), z.commit())
        assertEquals(listOf(2), tuned)
        // The timeout that was pending does nothing more.
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf(2), tuned)
    }

    @Test
    fun withoutAnExactNumberThePrefixWins() = runTest {
        val z = zapper()
        z.digit(1)
        z.digit(0)
        assertEquals(ZapTarget.ToIndex(4), z.commit())
    }

    @Test
    fun unknownDigitsReportNoMatch() = runTest {
        val z = zapper()
        z.digit(9)
        z.digit(9)
        assertEquals(ZapTarget.NoMatch("99"), z.commit())
        assertEquals(0, z.currentIndex)
    }

    @Test
    fun maxDigitsCommitsImmediately() = runTest {
        val z = LiveChannelZapper(listOf(Ch("12345")), { it.number }, -1, backgroundScope, { true }, maxDigits = 5)
        listOf(1, 2, 3, 4).forEach { assertNull(z.digit(it)) }
        assertEquals(ZapTarget.ToIndex(0), z.digit(5))
    }

    @Test
    fun loneZeroRecallsTheLastChannel() = runTest {
        val tuned = mutableListOf<Int>()
        val z = zapper(start = 0, tuned = tuned)
        z.step(1)
        z.step(1)
        assertEquals(2, z.currentIndex)
        z.digit(0)
        assertEquals(ZapTarget.ToIndex(1), z.commit())
        assertEquals(1, z.currentIndex)
        assertEquals(2, z.previousIndex)
        // Recall flips between the two.
        assertTrue(z.recall())
        assertEquals(2, z.currentIndex)
    }

    @Test
    fun recallWithoutHistoryDoesNothing() = runTest {
        val z = zapper()
        assertFalse(z.recall())
        z.digit(0)
        assertEquals(ZapTarget.NoMatch("0"), z.commit())
    }

    @Test
    fun cancelEntryDropsTheDigits() = runTest {
        val tuned = mutableListOf<Int>()
        val z = zapper(tuned = tuned)
        z.digit(5)
        z.cancelEntry()
        assertEquals("", z.pendingDigits)
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(emptyList(), tuned)
    }

    @Test
    fun syncCurrentRemembersThePrevious() = runTest {
        val z = zapper(start = 1)
        z.syncCurrent(3)
        assertEquals(3, z.currentIndex)
        assertEquals(1, z.previousIndex)
        assertEquals(ZapperState(3, 1, ""), z.state.value)
    }

    @Test
    fun indexForNumberMatchesExactBeforePrefix() {
        val list = listOf(Ch("100"), Ch("10"), Ch("007"))
        assertEquals(1, LiveChannelZapper.indexForNumber(list, { it.number }, "10"))
        assertEquals(0, LiveChannelZapper.indexForNumber(list, { it.number }, "100"))
        assertEquals(2, LiveChannelZapper.indexForNumber(list, { it.number }, "7"))
        assertNull(LiveChannelZapper.indexForNumber(list, { it.number }, ""))
    }
}
