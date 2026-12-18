package org.siloserver.silo.common.iptv.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What a channel-number entry or recall resolved to. */
sealed class ZapTarget {
    /** Tune the channel at [index] of the list. */
    data class ToIndex(val index: Int) : ZapTarget()

    /** The digits matched no channel. */
    data class NoMatch(val digits: String) : ZapTarget()
}

/** What the zapper shows: the tuned channel, the one before it and the digits typed so far. */
data class ZapperState(val currentIndex: Int, val previousIndex: Int?, val pendingDigits: String)

/**
 * Channel zapping for the live player, independent of the player (port of
 * Plezilo's `LiveChannelZapper`): channel up/down, number entry and
 * last-channel recall over the player's channel list.
 *
 * Zaps run one after another ([Mutex] is fair), so quick presses each start
 * from the channel the one before tuned. Number entry collects digits for
 * [entryTimeoutMs] after the last one (or up to [maxDigits]), then resolves:
 * the channel whose number is exactly the digits (leading zeros ignored), else
 * the first whose number starts with them. A lone `0` that no channel answers
 * recalls the previous channel, like a remote's "last" button.
 */
class LiveChannelZapper<T>(
    /** The player's channel list, in its zapping order. */
    val channels: List<T>,
    private val numberOf: (T) -> String?,
    currentIndex: Int,
    /** Runs the entry timeout. */
    private val scope: CoroutineScope,
    /** Asked to tune a channel (the player's zap). Returns whether it did. */
    private val onZap: suspend (index: Int) -> Boolean,
    val entryTimeoutMs: Long = 1_800,
    val maxDigits: Int = 5,
) {
    private val _state = MutableStateFlow(ZapperState(currentIndex, null, ""))
    val state: StateFlow<ZapperState> = _state.asStateFlow()

    private val queue = Mutex()
    private var entryJob: Job? = null

    val currentIndex: Int get() = _state.value.currentIndex
    val previousIndex: Int? get() = _state.value.previousIndex
    val pendingDigits: String get() = _state.value.pendingDigits
    val current: T? get() = channels.getOrNull(currentIndex)

    /** The channel the pending digits would tune now, for the overlay. */
    val pendingMatch: T? get() = indexForNumber(channels, numberOf, pendingDigits)?.let(channels::get)

    /** The player tuned [index] by itself (a zap from its own list). */
    fun syncCurrent(index: Int) {
        val s = _state.value
        if (index == s.currentIndex) return
        _state.value = s.copy(currentIndex = index, previousIndex = s.currentIndex)
    }

    /** Channel up (+1) or down (-1), wrapping around the list. */
    suspend fun step(delta: Int): Boolean {
        if (channels.isEmpty()) return false
        return queue.withLock {
            val size = channels.size
            tuneNow(Math.floorMod(currentIndex + delta, size))
        }
    }

    /** The previous channel, if any. */
    suspend fun recall(): Boolean {
        val previous = previousIndex ?: return false
        if (previous !in channels.indices) return false
        return tuneIndex(previous)
    }

    suspend fun tuneIndex(index: Int): Boolean = queue.withLock { tuneNow(index) }

    private suspend fun tuneNow(index: Int): Boolean {
        val from = currentIndex
        if (index == from || index !in channels.indices) return false
        val ok = onZap(index)
        if (ok) _state.value = _state.value.copy(currentIndex = index, previousIndex = from)
        return ok
    }

    /**
     * A digit key. Returns the resolution when the entry completed at once
     * ([maxDigits] reached), else null while waiting for more (the timeout
     * commits on its own).
     */
    suspend fun digit(digit: Int): ZapTarget? {
        if (digit !in 0..9) return null
        entryJob?.cancel()
        val digits = pendingDigits + digit
        _state.value = _state.value.copy(pendingDigits = digits)
        if (digits.length >= maxDigits) return commit()
        entryJob = scope.launch {
            delay(entryTimeoutMs)
            entryJob = null
            commit()
        }
        return null
    }

    /** End the entry now (timeout, OK). Tunes the match, or recalls on a lone 0. */
    suspend fun commit(): ZapTarget? {
        entryJob?.let { if (it.isActive) it.cancel() }
        entryJob = null
        val digits = pendingDigits
        if (digits.isEmpty()) return null
        _state.value = _state.value.copy(pendingDigits = "")
        val index = indexForNumber(channels, numberOf, digits)
        if (index != null) {
            tuneIndex(index)
            return ZapTarget.ToIndex(index)
        }
        val previous = previousIndex
        if (digits == "0" && previous != null) {
            recall()
            return ZapTarget.ToIndex(previous)
        }
        return ZapTarget.NoMatch(digits)
    }

    /** Drop a pending entry. */
    fun cancelEntry() {
        entryJob?.cancel()
        entryJob = null
        if (pendingDigits.isEmpty()) return
        _state.value = _state.value.copy(pendingDigits = "")
    }

    companion object {
        /**
         * The index of the channel numbered [digits]: an exact number (leading
         * zeros ignored), else the first number that starts with them.
         */
        fun <T> indexForNumber(channels: List<T>, numberOf: (T) -> String?, digits: String): Int? {
            if (digits.isEmpty()) return null
            val wanted = trimZeros(digits)
            channels.forEachIndexed { i, c -> if (numberOf(c)?.let(::trimZeros) == wanted) return i }
            channels.forEachIndexed { i, c -> if (numberOf(c)?.startsWith(digits) == true) return i }
            return null
        }

        private fun trimZeros(s: String): String = s.trim().replaceFirst(Regex("^0+(?=\\d)"), "")
    }
}
