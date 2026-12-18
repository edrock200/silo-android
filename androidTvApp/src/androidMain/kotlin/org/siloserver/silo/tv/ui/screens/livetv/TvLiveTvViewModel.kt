package org.siloserver.silo.tv.ui.screens.livetv

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.iptv.IptvChannelRef
import org.siloserver.silo.common.iptv.IptvError
import org.siloserver.silo.common.iptv.IptvGroup
import org.siloserver.silo.common.iptv.IptvNowNext
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvRecording
import org.siloserver.silo.common.iptv.IptvRecordingRule
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.IptvSource
import org.siloserver.silo.common.iptv.record.IptvRecorder

/** The Live TV tab's sub-tabs, in order. Movies and Series only show when a source has some. */
enum class TvLiveTab { Guide, Channels, Favorites, Recordings, Movies, Series }

/** One guide row's loaded programmes and the window they cover (epoch seconds). */
data class TvGuideRowData(val fromSec: Long, val toSec: Long, val programmes: List<IptvProgramme>)

data class TvLiveUiState(
    val loading: Boolean = true,
    val sources: List<IptvSource> = emptyList(),
    /** The shown channels after the group bar's filter. */
    val channels: List<IptvShownChannel> = emptyList(),
    val totalChannels: Int = 0,
    val groups: List<IptvGroup> = emptyList(),
    val filter: TvLiveFilter = TvLiveFilter.All,
    val favorites: List<IptvShownChannel> = emptyList(),
    val favoriteRefs: Set<IptvChannelRef> = emptySet(),
    /** Sources with movies (first) or series (second) stored. */
    val movieSources: List<IptvSource> = emptyList(),
    val seriesSources: List<IptvSource> = emptyList(),
    val recordings: List<IptvRecording> = emptyList(),
    val rules: List<IptvRecordingRule> = emptyList(),
    /** Reminder keys `sourceId|channelId|startSec`. */
    val reminders: Set<String> = emptySet(),
    /** A refresh of some enabled source is running (with rows read so far). */
    val refreshing: Boolean = false,
    val refreshCount: Int = 0,
    /** Every enabled source failed its last channel read: the first error. */
    val failure: IptvError? = null,
    val parentalUnlocked: Boolean = false,
    /** Guide window bounds (epoch seconds): the sources' past and future days. */
    val guideMinSec: Long = 0,
    val guideMaxSec: Long = Long.MAX_VALUE,
) {
    val tabs: List<TvLiveTab>
        get() = buildList {
            add(TvLiveTab.Guide)
            add(TvLiveTab.Channels)
            add(TvLiveTab.Favorites)
            add(TvLiveTab.Recordings)
            if (movieSources.isNotEmpty()) add(TvLiveTab.Movies)
            if (seriesSources.isNotEmpty()) add(TvLiveTab.Series)
        }

    val sourceNames: Map<String, String> get() = sources.associate { it.id to it.name }

    fun hasReminder(ref: IptvChannelRef, startSec: Long) = "${ref.sourceId}|${ref.channelId}|$startSec" in reminders

    fun recordingFor(ref: IptvChannelRef, startSec: Long): IptvRecording? = recordings.firstOrNull {
        it.sourceId == ref.sourceId && it.channelId == ref.channelId && it.startSec == startSec &&
            (it.state == org.siloserver.silo.common.iptv.IptvRecordingState.SCHEDULED ||
                it.state == org.siloserver.silo.common.iptv.IptvRecordingState.RECORDING)
    }
}

/**
 * Live TV's data: the filtered channel list, favourites, recordings and the
 * lazily loaded guide and now/next of the rows on screen. Lives as long as the
 * shell's back stack entry, so the guide's position survives a trip to the
 * player.
 */
class TvLiveTvViewModel(
    private val repository: IptvRepository,
    val recorder: IptvRecorder,
) : ViewModel() {
    private val _state = MutableStateFlow(TvLiveUiState())
    val state: StateFlow<TvLiveUiState> = _state.asStateFlow()

    private val _guide = MutableStateFlow<Map<IptvChannelRef, TvGuideRowData>>(emptyMap())
    val guide: StateFlow<Map<IptvChannelRef, TvGuideRowData>> = _guide.asStateFlow()

    private val _nowNext = MutableStateFlow<Map<IptvChannelRef, IptvNowNext>>(emptyMap())
    val nowNext: StateFlow<Map<IptvChannelRef, IptvNowNext>> = _nowNext.asStateFlow()

    /** The guide's cursor and window, kept across trips to the player. */
    var guideRow: Int = 0
    var guideAnchorSec: Long = 0
    var guideViewStartSec: Long = 0
    var tab: TvLiveTab = TvLiveTab.Guide
    /** The last focused row of each list tab (by [TvLiveTab.ordinal]). */
    val listIndex = IntArray(TvLiveTab.entries.size)

    private var loadJob: Job? = null
    private var guideJob: Job? = null
    private var lastGuideRequest: Pair<List<IptvChannelRef>, LongRange>? = null
    private var nowNextJob: Job? = null

    init {
        viewModelScope.launch {
            combine(repository.dataRevision, repository.parentalUnlocked, repository.sources) { a, b, c -> Triple(a, b, c) }
                .debounce(150)
                .collect { reload() }
        }
        viewModelScope.launch {
            repository.guideRevision.collect {
                // Re-read the rows on screen in place (no flash of empty rows).
                _nowNext.value = emptyMap()
                lastGuideRequest?.let { (refs, range) -> requestGuide(refs, range.first, range.last, force = true) }
            }
        }
        viewModelScope.launch {
            // Status of every source: refreshing, rows read, all failed.
            repository.sources.collectLatest { sources ->
                val enabled = sources.filter { it.enabled }
                if (enabled.isEmpty()) {
                    _state.update { it.copy(refreshing = false, refreshCount = 0, failure = null) }
                    return@collectLatest
                }
                combine(enabled.map { repository.status(it.id) }) { it.toList() }.collect { statuses ->
                    val running = statuses.filter { it.running }
                    val failure = if (statuses.isNotEmpty() && statuses.all { it.playlist.error != null && it.playlist.lastSuccessMs == null }) {
                        IptvError.fromMessage(statuses.first().playlist.error)
                    } else {
                        null
                    }
                    _state.update {
                        it.copy(refreshing = running.isNotEmpty(), refreshCount = running.sumOf { s -> s.count }, failure = failure)
                    }
                }
            }
        }
        viewModelScope.launch {
            // Keeps now/next and the now line fresh.
            while (isActive) {
                delay(60_000)
                _nowNext.value = emptyMap()
            }
        }
    }

    fun setFilter(filter: TvLiveFilter) {
        if (filter == _state.value.filter) return
        _state.update { it.copy(filter = filter) }
        guideRow = 0
        reload()
    }

    fun reload() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val sources = repository.sources.value
            val filter = _state.value.filter
            val all = repository.shownChannels()
            val groups = repository.groups()
            val favorites = repository.favorites()
            val favoriteRefs = favorites.mapTo(HashSet()) { it.ref }
            val channels = withContext(Dispatchers.Default) {
                when (filter) {
                    TvLiveFilter.All -> all
                    TvLiveFilter.Favorites -> favorites
                    TvLiveFilter.Recents -> repository.recents()
                    is TvLiveFilter.Group -> all.filter { it.channel.sourceId == filter.sourceId && it.channel.group == filter.name }
                }
            }
            val enabled = sources.filter { it.enabled }
            val counts = enabled.associateWith { runCatching { repository.vodCounts(it.id) }.getOrDefault(0 to 0) }
            val recordings = repository.recordings()
            val rules = repository.rules()
            val reminders = repository.reminders().mapTo(HashSet()) { "${it.sourceId}|${it.channelId}|${it.startSec}" }
            val nowSec = System.currentTimeMillis() / 1000
            val past = enabled.maxOfOrNull { it.config.epgPastDays } ?: 2
            val future = enabled.maxOfOrNull { it.config.epgFutureDays } ?: 3
            val chips = TvLiveGroups.chips(groups, sources.associate { it.id to it.name })
            _state.update {
                it.copy(
                    loading = false,
                    sources = sources,
                    channels = channels,
                    totalChannels = all.size,
                    groups = groups,
                    filter = TvLiveGroups.valid(filter, chips),
                    favorites = favorites,
                    favoriteRefs = favoriteRefs,
                    movieSources = counts.filter { (_, c) -> c.first > 0 }.keys.toList(),
                    seriesSources = counts.filter { (_, c) -> c.second > 0 }.keys.toList(),
                    recordings = recordings,
                    rules = rules,
                    reminders = reminders,
                    parentalUnlocked = repository.parentalUnlocked.value,
                    guideMinSec = TvGuideLayout.floorSlot(nowSec - past.coerceAtLeast(0) * 86_400L),
                    guideMaxSec = nowSec + (future.coerceAtLeast(1)) * 86_400L,
                )
            }
            if (guideRow > channels.lastIndex) guideRow = channels.lastIndex.coerceAtLeast(0)
            _guide.value = emptyMap()
            _nowNext.value = emptyMap()
            lastGuideRequest?.let { (refs, range) -> requestGuide(refs, range.first, range.last, force = true) }
        }
    }

    /**
     * Loads the guide of [refs] (the rows on screen) over [fromSec]..[toSec]
     * unless already loaded, and tells the repository which rows show (Xtream
     * channels without a guide fetch their own).
     */
    fun requestGuide(refs: List<IptvChannelRef>, fromSec: Long, toSec: Long, force: Boolean = false) {
        if (refs.isEmpty()) return
        lastGuideRequest = refs to (fromSec..toSec)
        val have = _guide.value
        val missing = if (force) refs else refs.filter { ref -> have[ref]?.let { it.fromSec > fromSec || it.toSec < toSec } ?: true }
        repository.guideRowsShown(refs)
        if (missing.isEmpty()) return
        guideJob?.cancel()
        guideJob = viewModelScope.launch {
            // Read a wider window than asked so stepping right or left does not re-read every row.
            val from = fromSec - 2 * 3600
            val to = toSec + 4 * 3600
            val loaded = runCatching { repository.schedule(missing, from, to) }.getOrNull() ?: return@launch
            _guide.update { current ->
                val base = if (current.size > GUIDE_CACHE_ROWS) current.filterKeys { it in refs } else current
                base + missing.associateWith { ref -> TvGuideRowData(from, to, loaded[ref].orEmpty()) }
            }
        }
    }

    /** Loads now/next of the rows on screen that have none yet. */
    fun requestNowNext(refs: List<IptvChannelRef>) {
        val missing = refs.filter { it !in _nowNext.value }
        if (missing.isEmpty()) return
        nowNextJob?.cancel()
        nowNextJob = viewModelScope.launch {
            val loaded = runCatching { repository.nowNext(missing) }.getOrNull() ?: return@launch
            _nowNext.update { current ->
                val base = if (current.size > GUIDE_CACHE_ROWS) current.filterKeys { it in refs } else current
                base + missing.associateWith { loaded[it] ?: IptvNowNext.EMPTY }
            }
        }
    }

    /** Toggles a favourite; returns the new state through [onDone]. */
    fun toggleFavorite(ref: IptvChannelRef, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val on = repository.toggleFavorite(ref)
            onDone(on)
        }
    }

    fun moveFavorite(index: Int, delta: Int) {
        val current = _state.value.favorites
        val next = current.moved(index, delta)
        if (next === current) return
        _state.update { it.copy(favorites = next) }
        viewModelScope.launch { repository.reorderFavorites(next.map { it.ref }) }
    }

    fun repository(): IptvRepository = repository

    companion object {
        /** Rows of guide/now-next kept in memory before off-screen rows are dropped. */
        const val GUIDE_CACHE_ROWS = 300
    }
}
