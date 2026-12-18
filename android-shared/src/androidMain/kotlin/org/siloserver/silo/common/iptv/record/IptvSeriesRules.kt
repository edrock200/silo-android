package org.siloserver.silo.common.iptv.record

import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.iptv.IptvChannel
import org.siloserver.silo.common.iptv.IptvGroupKind
import org.siloserver.silo.common.iptv.IptvLog
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvRecording
import org.siloserver.silo.common.iptv.IptvRecordingRule
import org.siloserver.silo.common.iptv.IptvRecordingState
import org.siloserver.silo.common.iptv.IptvRedactor
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvSource
import org.siloserver.silo.common.iptv.store.IptvStore
import org.siloserver.silo.common.iptv.sync.IptvRefreshScheduler

/**
 * Series rules ("Record series"): turning each [IptvRecordingRule] into
 * scheduled recordings (port of Plezilo's `IptvClientRules.expandRecordingRules`
 * and the DVR adapter's rule editing).
 *
 * A rule matches stored programmes by exact lower-cased title
 * ([IptvStore.programmesTitled]) on the rule's channel, or (with
 * `anyChannel`) on any channel of the source with the same guide key that is
 * not hidden (nor in a hidden or parental-locked group). `newOnly` keeps XMLTV
 * `<new/>` airings. Each episode is booked once per rule, keyed by
 * [episodeKey] (failed ones may be booked again, cancelled ones not), and a
 * channel + start already booked is never booked twice.
 *
 * Expansion works below the profile scope (every enabled source of the
 * device, or the one source refreshed), so rules of every profile keep
 * booking. It runs when a rule is made or edited, after every refresh of a
 * source ([IptvRefreshScheduler.events]) and at start-up after
 * [IptvRecorder.restore].
 */
class IptvSeriesRules(
    private val store: IptvStore,
    private val repository: IptvRepository,
    private val recorder: IptvRecorder,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val lock = Mutex()
    private var started = false

    /** Expand after start-up restore and after every refresh. Idempotent. */
    @Synchronized
    fun start(scheduler: IptvRefreshScheduler, scope: CoroutineScope) {
        if (started) return
        started = true
        scope.launch {
            recorder.awaitRestored()
            runCatching { expand() }.onFailure { IptvLog.w("series rules not expanded (${IptvRedactor.describe(it)})") }
            scheduler.events.collect { event ->
                if (!event.running) {
                    runCatching { expand(event.sourceId) }
                        .onFailure { IptvLog.w("series rules not expanded (${IptvRedactor.describe(it)})") }
                }
            }
        }
    }

    /** Make a rule and book what it matches now. Returns how many airings were booked. */
    suspend fun create(rule: IptvRecordingRule): Int {
        repository.saveRule(rule.copy(keepLast = rule.keepLast.coerceAtLeast(0)))
        val booked = expand(rule.sourceId)
        IptvLog.i("series rule made; $booked airing(s) scheduled")
        return booked
    }

    /**
     * Save an edited rule: its scheduled airings are dropped (what it booked
     * may no longer match), the guide is matched again and keep-last applied.
     */
    suspend fun update(rule: IptvRecordingRule): Int {
        val saved = rule.copy(keepLast = rule.keepLast.coerceAtLeast(0))
        repository.saveRule(saved)
        val scheduled = withContext(io) { store.recordings(rule.sourceId) }
            .filter { it.ruleId == rule.id && it.state == IptvRecordingState.SCHEDULED }
        for (r in scheduled) recorder.delete(r.id)
        val booked = expand(rule.sourceId)
        recorder.enforceKeepLast(saved)
        return booked
    }

    /** Delete a rule: its scheduled airings are cancelled, finished recordings stay. */
    suspend fun delete(ruleId: String) {
        repository.deleteRule(ruleId)
        IptvLog.i("series rule deleted")
    }

    /**
     * Book every future airing the rules match ([sourceId] only, or every
     * enabled source of every profile). Returns how many were booked.
     */
    suspend fun expand(sourceId: String? = null): Int = lock.withLock {
        val sources = withContext(io) {
            if (sourceId != null) listOfNotNull(store.source(sourceId)) else store.allSources()
        }.filter { it.enabled }
        var total = 0
        for (source in sources) total += expandSource(source)
        if (total > 0) IptvLog.i("series rules scheduled $total airing(s)")
        total
    }

    private suspend fun expandSource(source: IptvSource): Int {
        val rules = withContext(io) { store.rules(source.id) }
        if (rules.isEmpty()) return 0
        val nowSec = nowMs() / 1000
        val existing = withContext(io) { store.recordings(source.id) }
        val booked = existing.mapTo(HashSet()) { "${it.channelId}@${it.startSec}" }
        val newRows = ArrayList<IptvRecording>()
        for (rule in rules) {
            val have = existing.filter { it.ruleId == rule.id && it.state != IptvRecordingState.FAILED }
                .mapNotNullTo(HashSet()) { it.episode }
            val candidates = withContext(io) { candidates(source, rule, nowSec) }
            for ((channel, programme) in candidates) {
                val key = episodeKey(programme)
                val slot = "${channel.id}@${programme.startSec}"
                // Any channel: the first airing of an episode wins.
                if (key in have || slot in booked) continue
                newRows += IptvRecording(
                    id = UUID.randomUUID().toString(),
                    sourceId = source.id,
                    channelId = channel.id,
                    channelName = channel.name,
                    title = programme.subTitle?.takeIf { it.isNotBlank() }?.let { "${programme.title}: $it" } ?: programme.title,
                    startSec = programme.startSec,
                    stopSec = programme.stopSec,
                    state = IptvRecordingState.SCHEDULED,
                    ruleId = rule.id,
                    episode = key,
                )
                have += key
                booked += slot
            }
        }
        if (newRows.isEmpty()) return 0
        withContext(io) { newRows.dropLast(1).forEach(store::putRecording) }
        // One write through the repository: screens and the recorder reload once.
        repository.putRecording(newRows.last())
        return newRows.size
    }

    /** The rule's future airings with the channel that shows each, shifted, soonest first. Blocking. */
    private fun candidates(source: IptvSource, rule: IptvRecordingRule, nowSec: Long): List<Pair<IptvChannel, IptvProgramme>> {
        val programmes = store.programmesTitled(source.id, rule.title.lowercase(), nowSec - 86_400)
        if (programmes.isEmpty()) return emptyList()
        val keys = programmes.mapTo(HashSet()) { it.epgChannelId }
        val ids = LinkedHashSet<String>()
        ids += rule.channelId
        if (rule.anyChannel) ids += store.channelIdsByEpg(source.id, keys)
        val groups = store.groups(source.id, IptvGroupKind.LIVE, withCounts = false)
        val hiddenGroups = groups.filter { it.hidden }.mapTo(HashSet()) { it.name }
        val locked = source.config.lockedGroups.toSet()
        val byKey = HashMap<String, MutableList<IptvChannel>>()
        for (ch in store.channelsByIds(source.id, ids.toList())) {
            val own = ch.id == rule.channelId
            if (!own && !rule.anyChannel) continue
            if (ch.hidden || (ch.group != null && ch.group in hiddenGroups)) continue
            if (!own && ch.group != null && ch.group in locked) continue
            val key = ch.guideKey?.takeIf { it.isNotEmpty() } ?: continue
            byKey.getOrPut(key) { ArrayList() } += ch
        }
        val out = ArrayList<Pair<IptvChannel, IptvProgramme>>()
        for (p in programmes) {
            if (rule.newOnly && !p.isNew) continue
            for (ch in byKey[p.epgChannelId].orEmpty()) {
                val shifted = p.shifted(shiftSeconds(source, ch))
                if (shifted.stopSec <= nowSec) continue
                out += ch to shifted
            }
        }
        out.sortBy { it.second.startSec }
        return out
    }

    private fun shiftSeconds(source: IptvSource, ch: IptvChannel): Long =
        (source.config.epgShiftMinutes + ch.shiftMinutes) * 60L + Math.round((ch.tvgShiftHours ?: 0.0) * 3600)

    companion object {
        /**
         * What makes two airings the same episode: the guide's episode label,
         * else the sub-title, else (no way to tell) the start time.
         */
        fun episodeKey(p: IptvProgramme): String {
            p.episode?.trim()?.takeIf { it.isNotEmpty() }?.let { return "ep:${it.lowercase()}" }
            p.subTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { return "sub:${it.lowercase()}" }
            return "at:${p.startSec}"
        }
    }
}
