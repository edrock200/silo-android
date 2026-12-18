package org.siloserver.silo.common.iptv.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.siloserver.silo.common.iptv.IptvChannelRef
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvNowNext
import org.siloserver.silo.common.iptv.IptvRedactor

/**
 * Now/next of the channels a player shows (banner, mini guide, multiview
 * picker), read in batches and kept for a minute (or until the programme on
 * now ends).
 */
class IptvNowNextCache(
    private val scope: CoroutineScope,
    private val read: suspend (List<IptvChannelRef>) -> Map<IptvChannelRef, IptvNowNext>,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val freshMs: Long = 60_000,
) {
    private val _values = MutableStateFlow<Map<IptvChannelRef, IptvNowNext>>(emptyMap())
    val values: StateFlow<Map<IptvChannelRef, IptvNowNext>> = _values.asStateFlow()
    private val readAt = HashMap<IptvChannelRef, Long>()
    private val inFlight = HashSet<IptvChannelRef>()

    operator fun get(ref: IptvChannelRef): IptvNowNext? = _values.value[ref]

    /** Read [refs] that are missing or stale ([force]: read them all again). Main thread. */
    fun load(refs: List<IptvChannelRef>, force: Boolean = false) {
        val now = nowMs()
        val wanted = refs.distinct().filter { ref ->
            if (ref in inFlight) return@filter false
            if (force) return@filter true
            val at = readAt[ref] ?: return@filter true
            val ends = _values.value[ref]?.now?.stopSec?.times(1000)
            now - at > freshMs || (ends != null && ends <= now)
        }
        if (wanted.isEmpty()) return
        inFlight += wanted
        scope.launch {
            val result = runCatching { read(wanted) }
                .onFailure { IptvLog.w("now/next failed (${IptvRedactor.describe(it)})") }
                .getOrDefault(emptyMap())
            inFlight -= wanted.toSet()
            val at = nowMs()
            wanted.forEach { readAt[it] = at }
            _values.update { it + wanted.associateWith { ref -> result[ref] ?: IptvNowNext.EMPTY } }
        }
    }
}
