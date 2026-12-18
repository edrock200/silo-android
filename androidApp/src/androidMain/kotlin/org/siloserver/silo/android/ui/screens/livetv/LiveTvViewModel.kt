package org.siloserver.silo.android.ui.screens.livetv

import androidx.annotation.StringRes
import androidx.compose.runtime.mutableStateMapOf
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvChannelRef
import org.siloserver.silo.common.iptv.IptvGroup
import org.siloserver.silo.common.iptv.IptvNowNext
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvRecording
import org.siloserver.silo.common.iptv.IptvRecordingRule
import org.siloserver.silo.common.iptv.IptvRecordingState
import org.siloserver.silo.common.iptv.IptvReminder
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.IptvSource
import org.siloserver.silo.common.iptv.IptvSyncPhase
import org.siloserver.silo.common.iptv.record.IptvRecorder
import org.siloserver.silo.common.iptv.record.IptvSeriesRules

internal enum class LiveTvSubTab { Guide, Channels, Favorites, Recordings, Movies, Series }

/** A notice for the snackbar: a string resource and its arguments. */
internal data class LiveTvMessage(@StringRes val res: Int, val args: List<Any> = emptyList())

internal data class LiveTvState(
    val loaded: Boolean = false,
    val sources: List<IptvSource> = emptyList(),
    val channels: List<IptvShownChannel> = emptyList(),
    val groups: List<IptvGroup> = emptyList(),
    val favorites: List<IptvShownChannel> = emptyList(),
    val recents: List<IptvShownChannel> = emptyList(),
    val recordings: List<IptvRecording> = emptyList(),
    val rules: List<IptvRecordingRule> = emptyList(),
    val reminders: List<IptvReminder> = emptyList(),
    /** Sources with movies / series stored. */
    val movieSources: List<IptvSource> = emptyList(),
    val seriesSources: List<IptvSource> = emptyList(),
    val parentalUnlocked: Boolean = false,
    val hasPin: Boolean = false,
    /** Some enabled source has locked groups. */
    val hasLockedGroups: Boolean = false,
    /** Enabled sources still being read for the first time. */
    val refreshing: Boolean = false,
    /** Every enabled source failed its last playlist read (and has no channels). */
    val allFailed: Boolean = false,
    val failure: String? = null,
) {
    val favoriteRefs: Set<IptvChannelRef> get() = favorites.mapTo(HashSet()) { it.ref }
    val sourceNames: Map<String, String> get() = sources.associate { it.id to it.name }

    fun recordingFor(sourceId: String, channelId: String, startSec: Long): IptvRecording? = recordings.firstOrNull {
        it.sourceId == sourceId && it.channelId == channelId && it.startSec == startSec &&
            (it.state == IptvRecordingState.SCHEDULED || it.state == IptvRecordingState.RECORDING)
    }

    fun hasReminder(sourceId: String, channelId: String, startSec: Long): Boolean =
        reminders.any { it.sourceId == sourceId && it.channelId == channelId && it.startSec == startSec }

    fun ruleFor(sourceId: String, title: String): IptvRecordingRule? =
        rules.firstOrNull { it.sourceId == sourceId && it.title.equals(title, ignoreCase = true) }
}

/**
 * The Live TV tab's data. Everything is read from [IptvRepository] and reloaded
 * on its `dataRevision`; guide rows and now/next are loaded for what is on screen.
 */
internal class LiveTvViewModel(
    val repository: IptvRepository,
    val recorder: IptvRecorder,
    private val seriesRules: IptvSeriesRules,
) : ViewModel() {
    private val _state = MutableStateFlow(LiveTvState())
    val state: StateFlow<LiveTvState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<LiveTvMessage>(extraBufferCapacity = 4)
    val messages: SharedFlow<LiveTvMessage> = _messages.asSharedFlow()

    /** Now/next by channel (for rows on screen). */
    val nowNext = mutableStateMapOf<IptvChannelRef, IptvNowNext>()

    /** Guide rows of [guideWindow] by channel. */
    val schedule = mutableStateMapOf<IptvChannelRef, List<IptvProgramme>>()
    private var scheduleWindow: LongRange? = null
    private val scheduleRequested = HashSet<IptvChannelRef>()
    private var scheduleJob: Job? = null

    private val _tab = MutableStateFlow(LiveTvSubTab.Guide)
    val tab: StateFlow<LiveTvSubTab> = _tab.asStateFlow()

    private val _filterKey = MutableStateFlow(GroupFilter.All.key)
    val filterKey: StateFlow<String> = _filterKey.asStateFlow()

    private val _dayOffset = MutableStateFlow(0)
    val dayOffset: StateFlow<Int> = _dayOffset.asStateFlow()

    init {
        viewModelScope.launch {
            combine(repository.dataRevision, repository.sources, repository.parentalUnlocked) { rev, _, _ -> rev }
                .collect { reload() }
        }
        viewModelScope.launch {
            repository.guideRevision.collect {
                // Per-channel guides arrived: re-read the rows on screen.
                val refs = scheduleRequested.toList()
                if (refs.isNotEmpty()) loadSchedule(refs, force = true)
                refreshNowNext()
            }
        }
        viewModelScope.launch {
            // Now/next goes stale as programmes end.
            while (true) {
                delay(60_000)
                refreshNowNext()
            }
        }
    }

    fun selectTab(tab: LiveTvSubTab) {
        _tab.value = tab
    }

    fun selectFilter(key: String) {
        _filterKey.value = key
    }

    fun selectDay(offset: Int) {
        if (_dayOffset.value == offset) return
        _dayOffset.value = offset
    }

    private suspend fun reload() {
        val repo = repository
        val sources = repo.sources.value
        val enabled = sources.filter { it.enabled }
        val channels = runCatching { repo.shownChannels() }.getOrDefault(emptyList())
        val groups = runCatching { repo.groups() }.getOrDefault(emptyList())
        val favorites = runCatching { repo.favorites() }.getOrDefault(emptyList())
        val recents = runCatching { repo.recents() }.getOrDefault(emptyList())
        val recordings = runCatching { repo.recordings() }.getOrDefault(emptyList())
        val rules = runCatching { repo.rules() }.getOrDefault(emptyList())
        val reminders = runCatching { repo.reminders() }.getOrDefault(emptyList())
        val movieSources = ArrayList<IptvSource>()
        val seriesSources = ArrayList<IptvSource>()
        for (s in enabled.filter { it.config.hasVod }) {
            val (m, se) = runCatching { repo.vodCounts(s.id) }.getOrDefault(0 to 0)
            if (m > 0) movieSources += s
            if (se > 0) seriesSources += s
        }
        val statuses = enabled.map { repo.status(it.id).value }
        val refreshing = channels.isEmpty() && statuses.any { it.running }
        val failedMessages = statuses.mapNotNull { st -> st.playlist.error ?: st.message.takeIf { st.phase == IptvSyncPhase.FAILED } }
        val allFailed = channels.isEmpty() && enabled.isNotEmpty() && !refreshing && failedMessages.size == enabled.size
        _state.value = LiveTvState(
            loaded = true,
            sources = sources,
            channels = channels,
            groups = groups,
            favorites = favorites,
            recents = recents,
            recordings = recordings,
            rules = rules,
            reminders = reminders,
            movieSources = movieSources,
            seriesSources = seriesSources,
            parentalUnlocked = repo.parentalUnlocked.value,
            hasPin = runCatching { repo.hasParentalPin() }.getOrDefault(false),
            hasLockedGroups = enabled.any { it.config.lockedGroups.isNotEmpty() },
            refreshing = refreshing,
            allFailed = allFailed,
            failure = failedMessages.firstOrNull(),
        )
        // Channels and guides may have changed: re-read what was loaded.
        refreshNowNext()
        val refs = scheduleRequested.toList()
        if (refs.isNotEmpty()) loadSchedule(refs, force = true)
        // The tab picks a sub-tab that still exists.
        val tab = _tab.value
        if ((tab == LiveTvSubTab.Movies && movieSources.isEmpty()) || (tab == LiveTvSubTab.Series && seriesSources.isEmpty())) {
            _tab.value = LiveTvSubTab.Guide
        }
    }

    /** While refreshing for the first time, follow the status so the empty state updates. */
    fun watchRefreshing() {
        viewModelScope.launch {
            val ids = _state.value.sources.filter { it.enabled }.map { it.id }
            if (ids.isEmpty()) return@launch
            combine(ids.map { repository.status(it) }) { list -> list.any { it.running } }
                .distinctUntilChanged()
                .collect { running -> _state.update { it.copy(refreshing = running && it.channels.isEmpty()) } }
        }
    }

    // ---- guide and now/next -------------------------------------------------

    /** Load now/next for [refs] not loaded yet. */
    fun loadNowNext(refs: List<IptvChannelRef>) {
        val missing = refs.filter { it !in nowNext }
        if (missing.isEmpty()) return
        missing.forEach { nowNext[it] = IptvNowNext.EMPTY }
        viewModelScope.launch {
            val map = runCatching { repository.nowNext(missing) }.getOrDefault(emptyMap())
            for (ref in missing) nowNext[ref] = map[ref] ?: IptvNowNext.EMPTY
        }
    }

    /** Re-read now/next of the channels loaded so far (keeps the old values until the answer). */
    private fun refreshNowNext() {
        val refs = nowNext.keys.toList()
        if (refs.isEmpty()) return
        viewModelScope.launch {
            val map = runCatching { repository.nowNext(refs) }.getOrNull() ?: return@launch
            for (ref in refs) nowNext[ref] = map[ref] ?: IptvNowNext.EMPTY
        }
    }

    /** Guide rows of [window] for [refs] (rows on screen); asks the provider for per-channel guides where missing. */
    fun loadSchedule(refs: List<IptvChannelRef>, window: LongRange? = null, force: Boolean = false) {
        if (window != null && window != scheduleWindow) {
            scheduleWindow = window
            schedule.clear()
            scheduleRequested.clear()
        }
        val w = scheduleWindow ?: return
        val wanted = if (force) refs else refs.filter { it !in scheduleRequested }
        if (wanted.isEmpty()) return
        scheduleRequested += wanted
        repository.guideRowsShown(wanted)
        scheduleJob = viewModelScope.launch {
            val map = runCatching { repository.schedule(wanted, w.first, w.last + 1) }.getOrDefault(emptyMap())
            if (scheduleWindow != w) return@launch
            for (ref in wanted) schedule[ref] = map[ref].orEmpty()
        }
    }

    // ---- actions ----------------------------------------------------------------

    fun toggleFavorite(channel: IptvShownChannel) {
        viewModelScope.launch {
            val added = repository.toggleFavorite(channel.ref)
            _messages.tryEmit(
                LiveTvMessage(
                    if (added) CommonR.string.fork_iptv_player_favoriteAdded else CommonR.string.fork_iptv_player_favoriteRemoved,
                    listOf(channel.channel.name),
                ),
            )
        }
    }

    fun moveFavorite(index: Int, delta: Int) {
        val list = GroupBarModel.move(_state.value.favorites, index, delta)
        if (list === _state.value.favorites) return
        _state.update { it.copy(favorites = list) }
        viewModelScope.launch { repository.reorderFavorites(list.map { it.ref }) }
    }

    fun record(channel: IptvShownChannel, programme: IptvProgramme) {
        viewModelScope.launch {
            runCatching {
                repository.scheduleRecording(channel.channel.sourceId, channel.channel.id, programme, channel.channel.name)
            }.onSuccess {
                _messages.tryEmit(LiveTvMessage(CommonR.string.fork_iptv_player_recordingScheduled, listOf(programme.title)))
                maybeClosedHint()
            }.onFailure { _messages.tryEmit(LiveTvMessage(CommonR.string.fork_iptv_player_actionFailed)) }
        }
    }

    fun recordSeries(channel: IptvShownChannel, programme: IptvProgramme, anyChannel: Boolean, newOnly: Boolean, keepLast: Int) {
        viewModelScope.launch {
            runCatching {
                seriesRules.create(
                    repository.newRule(
                        channel.channel.sourceId, programme.title, channel.channel.id, channel.channel.name,
                        anyChannel = anyChannel, newOnly = newOnly, keepLast = keepLast,
                    ),
                )
            }.onSuccess { booked ->
                _messages.tryEmit(LiveTvMessage(CommonR.string.fork_iptv_phone_seriesBooked, listOf(programme.title, booked)))
                maybeClosedHint()
            }.onFailure { _messages.tryEmit(LiveTvMessage(CommonR.string.fork_iptv_player_actionFailed)) }
        }
    }

    fun updateRule(rule: IptvRecordingRule) {
        viewModelScope.launch {
            runCatching { seriesRules.update(rule) }
                .onFailure { _messages.tryEmit(LiveTvMessage(CommonR.string.fork_iptv_player_actionFailed)) }
        }
    }

    fun deleteRule(ruleId: String) {
        viewModelScope.launch { runCatching { seriesRules.delete(ruleId) } }
    }

    /** Cancel a scheduled recording or stop a running one. */
    fun stopRecording(id: String) {
        viewModelScope.launch { runCatching { recorder.stop(id) } }
    }

    fun deleteRecording(id: String) {
        viewModelScope.launch { runCatching { recorder.delete(id) } }
    }

    fun toggleReminder(channel: IptvShownChannel, programme: IptvProgramme) {
        viewModelScope.launch {
            val set = runCatching {
                repository.toggleReminder(channel.channel.sourceId, channel.channel.id, programme, channel.channel.name)
            }.getOrNull() ?: return@launch
            _messages.tryEmit(
                LiveTvMessage(
                    if (set) CommonR.string.fork_iptv_player_reminderSet else CommonR.string.fork_iptv_player_reminderRemoved,
                    listOf(programme.title),
                ),
            )
        }
    }

    /** Unlock locked groups; false when the PIN is wrong. */
    suspend fun unlock(pin: String): Boolean = repository.unlockParental(pin)

    fun lock() = repository.lockParental()

    private var closedHintShown = false

    private fun maybeClosedHint() {
        if (closedHintShown || ClosedHintOnce.shown) return
        closedHintShown = true
        ClosedHintOnce.shown = true
        _messages.tryEmit(LiveTvMessage(CommonR.string.fork_iptv_rec_closedHint))
    }
}

/** The "recordings run while Silo is open" hint is shown once per app run. */
internal object ClosedHintOnce {
    @Volatile var shown = false
}
