package org.siloserver.silo.tv.ui.screens.livetv

import org.siloserver.silo.tv.ui.focus.claimFocusOrReport
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvGroupKind
import org.siloserver.silo.common.iptv.IptvProgramme
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.record.IptvRecorder
import org.siloserver.silo.tv.ui.components.TvFilterChip
import org.siloserver.silo.tv.ui.components.TvLoadingScreen
import org.siloserver.silo.tv.ui.components.TvTextInputDialog
import org.siloserver.silo.tv.ui.focus.TvContentInitialFocusMaxAttempts
import org.siloserver.silo.tv.ui.focus.TvObservedFocusResult
import org.siloserver.silo.tv.ui.focus.requestFocusUntilObserved
import org.siloserver.silo.tv.ui.theme.TvSkyline

private enum class LiveZone { Tabs, Bar, Content }

/**
 * The Live TV tab (shown while the profile has an IPTV source with channels):
 * Guide, Channels, Favorites, Recordings and, when a source has some, Movies
 * and Series. Follows the shell-tab contract of `TvCalendarScreen`:
 * [focusRequest] (bumped when the tab is chosen in the bar) puts focus on the
 * selected sub-tab, [onInitialContentFocus] reports it landed, and the Up
 * fallback registered through [onContentUpFallbackChanged] walks the guide's
 * rows and the header before handing Up to the bar ([onMoveUpToMenu]).
 */
@Composable
fun TvLiveTvScreen(
    onInitialContentFocus: () -> Unit = {},
    onMoveUpToMenu: () -> Unit = {},
    focusRequest: Int = 0,
    onContentUpFallbackChanged: ((((Boolean) -> Boolean)?) -> Unit)? = null,
    onOpenSettings: () -> Unit = {},
) {
    val repository: IptvRepository = koinInject()
    val recorder: IptvRecorder = koinInject()
    val viewModel: TvLiveTvViewModel = viewModel(key = "iptv-livetv") { TvLiveTvViewModel(repository, recorder) }
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val resources = LocalResources.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var tab by remember { mutableStateOf(viewModel.tab) }
    LaunchedEffect(state.tabs) { if (tab !in state.tabs) tab = TvLiveTab.Guide }
    LaunchedEffect(tab) { viewModel.tab = tab }

    val tabRequesters = remember { TvLiveTab.entries.associateWith { FocusRequester() } }
    val barFirst = remember { FocusRequester() }
    val gridRequester = remember { FocusRequester() }
    val listRestore = remember { FocusRequester() }
    val recRestore = remember { FocusRequester() }
    val vodFirst = remember { FocusRequester() }
    var zone by remember { mutableStateOf<LiveZone?>(null) }
    var gridFocused by remember { mutableStateOf(false) }
    // A trip to the player (or a page) sets this; coming back puts focus where it was.
    var returnPending by rememberSaveable { mutableStateOf(false) }
    val listIndex = viewModel.listIndex
    var refocusContent by remember { mutableIntStateOf(0) }

    val nowSec = System.currentTimeMillis() / 1000
    val cursor = remember {
        TvGuideCursor(
            viewModel.guideRow,
            viewModel.guideAnchorSec.takeIf { it > 0 } ?: nowSec,
            viewModel.guideViewStartSec.takeIf { it > 0 } ?: TvGuideLayout.windowAtNow(nowSec),
        )
    }
    val guideList = rememberLazyListState(initialFirstVisibleItemIndex = (viewModel.guideRow - 2).coerceAtLeast(0))
    val channelList = rememberLazyListState((listIndex[TvLiveTab.Channels.ordinal] - 2).coerceAtLeast(0))
    val favoriteList = rememberLazyListState((listIndex[TvLiveTab.Favorites.ordinal] - 2).coerceAtLeast(0))
    val recordingList = rememberLazyListState((listIndex[TvLiveTab.Recordings.ordinal] - 2).coerceAtLeast(0))
    val movieGrid = rememberLazyGridState()
    val seriesGrid = rememberLazyGridState()

    var details by remember { mutableStateOf<Pair<IptvShownChannel, IptvProgramme>?>(null) }
    var unlocking by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }
    var reorder by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(Unit) { TvIptvNav.requests.collect { returnPending = true } }
    fun open(route: String) {
        returnPending = true
        TvIptvNav.open(route)
    }
    fun play(ch: IptvShownChannel) = open(IptvRoutes.livePlayer(ch.ref.sourceId, ch.ref.channelId))
    val addedText = stringResource(CommonR.string.fork_iptv_player_favoriteAdded, "%s")
    val removedText = stringResource(CommonR.string.fork_iptv_player_favoriteRemoved, "%s")
    fun toggleFavorite(ch: IptvShownChannel) {
        viewModel.toggleFavorite(ch.ref) { on ->
            Toast.makeText(context, (if (on) addedText else removedText).replace("%s", ch.channel.name), Toast.LENGTH_SHORT).show()
        }
    }

    fun contentRequester(): FocusRequester = when (tab) {
        TvLiveTab.Guide -> gridRequester
        TvLiveTab.Channels, TvLiveTab.Favorites -> listRestore
        TvLiveTab.Recordings -> recRestore
        TvLiveTab.Movies, TvLiveTab.Series -> vodFirst
    }
    val showBar = tab == TvLiveTab.Guide || tab == TvLiveTab.Channels

    fun focusHeader(): Boolean {
        val tabRequester = tabRequesters.getValue(tab)
        // The bar's first chip may be scrolled out of composition: then the sub-tab.
        if (showBar && zone == LiveZone.Content && barFirst.claimFocusOrReport("iptv_live_bar", "header")) return true
        return tabRequester.claimFocusOrReport("iptv_live_subtab", "header")
    }

    // Shell hand-off: selecting the tab in the bar lands on the selected sub-tab.
    var lastFocusRequest by rememberSaveable { mutableIntStateOf(-1) }
    LaunchedEffect(refocusContent) {
        if (refocusContent == 0) return@LaunchedEffect
        claimIptvFocus { contentRequester() }
    }
    LaunchedEffect(focusRequest) {
        if (returnPending) {
            val result = requestFocusUntilObserved(
                maxAttempts = TvContentInitialFocusMaxAttempts,
                awaitAttempt = { withFrameNanos { } },
                requestFocus = { contentRequester().requestFocus() },
                isFocused = { zone == LiveZone.Content },
            )
            returnPending = false
            lastFocusRequest = focusRequest
            if (result == TvObservedFocusResult.Focused) onInitialContentFocus()
            return@LaunchedEffect
        }
        if (focusRequest == lastFocusRequest) return@LaunchedEffect
        lastFocusRequest = focusRequest
        withFrameNanos { }
        val result = requestFocusUntilObserved(
            maxAttempts = TvContentInitialFocusMaxAttempts,
            awaitAttempt = { withFrameNanos { } },
            requestFocus = { tabRequesters.getValue(tab).requestFocus() },
            isFocused = { zone == LiveZone.Tabs },
        )
        if (result == TvObservedFocusResult.Focused) onInitialContentFocus()
    }

    // Up: the guide walks its rows, content steps into the header, the header
    // into the sub-tabs, the sub-tabs hand over to the bar.
    val upFallback by rememberUpdatedState<(Boolean) -> Boolean> { isRepeat ->
        when (zone) {
            LiveZone.Tabs, null -> {
                if (!isRepeat) onMoveUpToMenu()
                true
            }
            LiveZone.Bar -> {
                tabRequesters.getValue(tab).requestFocus()
                true
            }
            LiveZone.Content -> when {
                gridFocused && cursor.row > 0 -> {
                    cursor.row--
                    true
                }
                gridFocused -> {
                    if (!isRepeat) focusHeader()
                    true
                }
                else -> {
                    val moved = focusManager.moveFocus(FocusDirection.Up)
                    if (!moved && !isRepeat) focusHeader()
                    true
                }
            }
        }
    }
    val registration: (Boolean) -> Boolean = remember { { isRepeat -> upFallback(isRepeat) } }
    DisposableEffect(onContentUpFallbackChanged, registration) {
        onContentUpFallbackChanged?.invoke(registration)
        onDispose { onContentUpFallbackChanged?.invoke(registration) }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(start = TvSkyline.safeAreaX, end = TvSkyline.safeAreaX, top = TvSkyline.barTopInset + TvSkyline.barHeight + 22.dp),
        ) {
            // Sub-tabs and the multiview button.
            Row(
                Modifier
                    .fillMaxWidth()
                    .onFocusChanged { if (it.hasFocus) zone = LiveZone.Tabs },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.tabs.forEach { t ->
                    TvFilterChip(
                        text = stringResource(t.label()),
                        selected = t == tab,
                        onClick = { tab = t },
                        modifier = Modifier
                            .focusRequester(tabRequesters.getValue(t))
                            .onFocusChanged { if (it.isFocused && t != tab) tab = t },
                    )
                }
                Spacer(Modifier.weight(1f))
                if (state.refreshing) {
                    CircularProgressIndicator(modifier = Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp, color = Color.White)
                }
                if (state.totalChannels > 0) {
                    TvFilterChip(
                        text = stringResource(CommonR.string.fork_iptv_player_multiview),
                        selected = false,
                        onClick = { open(IptvRoutes.multiview()) },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            if (showBar && state.totalChannels > 0) {
                val chips = remember(state.groups, state.sources) { TvLiveGroups.chips(state.groups, state.sourceNames) }
                val hasLocked = state.sources.any { it.enabled && it.config.lockedGroups.isNotEmpty() }
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { if (it.hasFocus) zone = LiveZone.Bar },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                ) {
                    if (tab == TvLiveTab.Guide) {
                        item(key = "now") {
                            TvFilterChip(
                                text = stringResource(CommonR.string.fork_iptv_player_now),
                                selected = false,
                                onClick = { cursor.jumpTo(System.currentTimeMillis() / 1000, state.guideMinSec, state.guideMaxSec) },
                                modifier = Modifier.focusRequester(barFirst),
                            )
                        }
                        item(key = "prevDay") {
                            TvFilterChip(text = "‹ " + stringResource(CommonR.string.fork_iptv_tv_day), selected = false, onClick = { cursor.shiftDays(-1, state.guideMinSec, state.guideMaxSec) })
                        }
                        item(key = "nextDay") {
                            TvFilterChip(text = stringResource(CommonR.string.fork_iptv_tv_day) + " ›", selected = false, onClick = { cursor.shiftDays(1, state.guideMinSec, state.guideMaxSec) })
                        }
                    }
                    itemsIndexed(chips, key = { _, c -> c.filter.key }) { index, chip ->
                        val label = chip.label ?: stringResource(
                            when (chip.filter) {
                                TvLiveFilter.Favorites -> CommonR.string.fork_iptv_tv_favorites
                                TvLiveFilter.Recents -> CommonR.string.fork_iptv_tv_recents
                                else -> CommonR.string.fork_iptv_tv_all
                            },
                        )
                        TvFilterChip(
                            text = label,
                            selected = chip.filter == state.filter,
                            onClick = { viewModel.setFilter(chip.filter); cursor.row = 0 },
                            modifier = if (index == 0 && tab != TvLiveTab.Guide) Modifier.focusRequester(barFirst) else Modifier,
                        )
                    }
                    if (hasLocked) {
                        item(key = "locked") {
                            TvFilterChip(
                                text = stringResource(if (state.parentalUnlocked) CommonR.string.fork_iptv_tv_hideLocked else CommonR.string.fork_iptv_tv_showLocked),
                                selected = state.parentalUnlocked,
                                onClick = {
                                    if (state.parentalUnlocked) repository.lockParental() else { unlockError = null; unlocking = true }
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .onFocusChanged { if (it.hasFocus) zone = LiveZone.Content },
            ) {
                val needsChannels = tab == TvLiveTab.Guide || tab == TvLiveTab.Channels
                when {
                    state.loading -> TvLoadingScreen()
                    needsChannels && state.totalChannels == 0 -> TvLiveEmptyState(state, onOpenSettings)
                    tab == TvLiveTab.Guide -> if (state.channels.isEmpty()) {
                        TvLiveMessage(stringResource(CommonR.string.fork_iptv_tv_noChannelsHere))
                    } else {
                        TvIptvGuideGrid(
                            viewModel = viewModel,
                            state = state,
                            cursor = cursor,
                            listState = guideList,
                            focusRequester = gridRequester,
                            onFocusChanged = { gridFocused = it },
                            onOpen = { ch, p -> if (p != null) details = ch to p else play(ch) },
                            onToggleFavorite = ::toggleFavorite,
                        )
                    }
                    tab == TvLiveTab.Channels -> if (state.channels.isEmpty()) {
                        TvLiveMessage(stringResource(CommonR.string.fork_iptv_tv_noChannelsHere))
                    } else {
                        TvLiveChannelList(
                            viewModel = viewModel,
                            state = state,
                            channels = state.channels,
                            listState = channelList,
                            restoreIndex = listIndex[TvLiveTab.Channels.ordinal].coerceAtMost(state.channels.lastIndex),
                            restoreFocusRequester = listRestore,
                            onFocusedIndex = { listIndex[TvLiveTab.Channels.ordinal] = it },
                            onClick = { _, ch -> play(ch) },
                            onLongClick = { _, ch -> toggleFavorite(ch) },
                        )
                    }
                    tab == TvLiveTab.Favorites -> if (state.favorites.isEmpty()) {
                        TvLiveMessage(stringResource(CommonR.string.fork_iptv_tv_noFavorites))
                    } else {
                        TvLiveChannelList(
                            viewModel = viewModel,
                            state = state,
                            channels = state.favorites,
                            listState = favoriteList,
                            restoreIndex = listIndex[TvLiveTab.Favorites.ordinal].coerceAtMost(state.favorites.lastIndex),
                            restoreFocusRequester = listRestore,
                            onFocusedIndex = { listIndex[TvLiveTab.Favorites.ordinal] = it },
                            onClick = { _, ch -> play(ch) },
                            onLongClick = { index, _ -> reorder = index },
                        )
                    }
                    tab == TvLiveTab.Recordings -> TvLiveRecordings(
                        viewModel = viewModel,
                        state = state,
                        listState = recordingList,
                        firstFocusRequester = recRestore,
                        restoreIndex = listIndex[TvLiveTab.Recordings.ordinal],
                        onFocusedIndex = { listIndex[TvLiveTab.Recordings.ordinal] = it },
                    )
                    tab == TvLiveTab.Movies -> TvLiveVod(IptvGroupKind.MOVIE, state.movieSources, movieGrid, vodFirst)
                    tab == TvLiveTab.Series -> TvLiveVod(IptvGroupKind.SERIES, state.seriesSources, seriesGrid, vodFirst)
                }
            }
            if (tab == TvLiveTab.Favorites && state.favorites.isNotEmpty()) {
                Text(stringResource(CommonR.string.fork_iptv_tv_favoritesHint), color = IptvMuted, style = IptvSmallText, modifier = Modifier.padding(vertical = 6.dp))
            } else if (tab == TvLiveTab.Guide || tab == TvLiveTab.Channels) {
                Text(stringResource(CommonR.string.fork_iptv_tv_guideHint), color = IptvMuted, style = IptvSmallText, modifier = Modifier.padding(vertical = 6.dp))
            }
        }
    }

    details?.let { (ch, p) ->
        TvIptvProgrammeDialog(channel = ch, programme = p, onDismiss = {
            details = null
            refocusContent++
        }, onChanged = viewModel::reload)
    }

    reorder?.let { index ->
        val ch = state.favorites.getOrNull(index)
        if (ch == null) {
            reorder = null
        } else {
            val removed = stringResource(CommonR.string.fork_iptv_player_favoriteRemoved, ch.channel.name)
            TvIptvActionDialog(
                title = ch.channel.name,
                message = stringResource(CommonR.string.fork_iptv_tv_position, index + 1, state.favorites.size),
                actions = buildList {
                    add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_moveUp)) { viewModel.moveFavorite(index, -1); reorder = (index - 1).coerceAtLeast(0) })
                    add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_moveDown)) { viewModel.moveFavorite(index, 1); reorder = (index + 1).coerceAtMost(state.favorites.lastIndex) })
                    add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_removeFavorite)) {
                        reorder = null
                        viewModel.toggleFavorite(ch.ref) { Toast.makeText(context, removed, Toast.LENGTH_SHORT).show() }
                    })
                    add(TvIptvAction(stringResource(CommonR.string.fork_iptv_tv_done)) { reorder = null })
                },
                onDismiss = { reorder = null },
            )
        }
    }

    if (unlocking) {
        TvTextInputDialog(
            title = stringResource(CommonR.string.fork_iptv_tv_showLocked),
            label = stringResource(CommonR.string.fork_iptv_tv_pin),
            confirmLabel = stringResource(CommonR.string.fork_iptv_tv_unlock),
            keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword,
            errorMessage = unlockError,
            onConfirm = { pin ->
                scope.launch {
                    if (repository.unlockParental(pin)) {
                        unlocking = false
                    } else {
                        unlockError = resources.getString(
                            if (repository.hasParentalPin()) CommonR.string.fork_iptv_tv_pinWrong else CommonR.string.fork_iptv_tv_pinNone,
                        )
                    }
                }
            },
            onDismiss = { unlocking = false },
        )
    }
}

private fun TvLiveTab.label(): Int = when (this) {
    TvLiveTab.Guide -> CommonR.string.fork_iptv_tv_tabGuide
    TvLiveTab.Channels -> CommonR.string.fork_iptv_player_channels
    TvLiveTab.Favorites -> CommonR.string.fork_iptv_tv_favorites
    TvLiveTab.Recordings -> CommonR.string.fork_iptv_rec_channel
    TvLiveTab.Movies -> CommonR.string.fork_iptv_tv_movies
    TvLiveTab.Series -> CommonR.string.fork_iptv_tv_series
}

@Composable
private fun TvLiveMessage(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = IptvMuted, fontSize = 16.sp)
    }
}

/** No channels: still reading (with the count), every source failed, or nothing yet. */
@Composable
private fun TvLiveEmptyState(state: TvLiveUiState, onOpenSettings: () -> Unit) {
    val failure = rememberIptvErrorText(state.failure)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            when {
                state.refreshing -> {
                    CircularProgressIndicator(color = Color.White)
                    Text(
                        if (state.refreshCount > 0) stringResource(CommonR.string.fork_iptv_tv_readingCount, state.refreshCount)
                        else stringResource(CommonR.string.fork_iptv_tv_reading),
                        color = Color.White,
                        fontSize = 17.sp,
                    )
                }
                state.failure != null -> {
                    Text(stringResource(CommonR.string.fork_iptv_tv_allFailed), color = Color.White, fontSize = 18.sp)
                    failure?.let { Text(it, color = IptvMuted, fontSize = 15.sp) }
                }
                else -> Text(stringResource(CommonR.string.fork_iptv_tv_noChannels), color = Color.White, fontSize = 18.sp)
            }
            if (!state.refreshing) {
                Button(onClick = onOpenSettings) { Text(stringResource(CommonR.string.fork_iptv_tv_openSettings)) }
            }
        }
    }
}
