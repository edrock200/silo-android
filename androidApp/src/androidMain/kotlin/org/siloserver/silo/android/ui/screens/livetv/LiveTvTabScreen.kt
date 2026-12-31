package org.siloserver.silo.android.ui.screens.livetv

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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.android.ui.components.TabHeaderRowHeight
import org.siloserver.silo.android.ui.components.TopBarEdgeMargin
import org.siloserver.silo.android.ui.components.TopBarIconButton
import org.siloserver.silo.android.ui.navigation.LocalBottomChromeInset
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvGroupKind
import org.siloserver.silo.common.iptv.IptvRepository
import org.siloserver.silo.common.iptv.IptvRoutes
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.record.IptvRecorder
import org.siloserver.silo.common.iptv.record.IptvSeriesRules

/**
 * The phone's Live TV tab (shown while the profile has IPTV channels): Guide,
 * Channels, Favorites, Recordings, Movies, Series. Paints its own header like
 * Calendar; [headerActions] are the shared search/profile actions, with the
 * page's own action (multiview) in the same pill.
 */
@Composable
fun LiveTvTabScreen(
    navController: NavHostController,
    headerActions: @Composable (pageAction: (@Composable () -> Unit)?) -> Unit,
) {
    val repository: IptvRepository = koinInject()
    val recorder: IptvRecorder = koinInject()
    val rules: IptvSeriesRules = koinInject()
    val viewModel: LiveTvViewModel = viewModel { LiveTvViewModel(repository, recorder, rules) }
    val state by viewModel.state.collectAsState()
    val recorderState by recorder.state.collectAsState()
    val tab by viewModel.tab.collectAsState()
    val filterKey by viewModel.filterKey.collectAsState()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf<ProgrammeTarget?>(null) }
    var reorderFavorites by rememberSaveable { mutableStateOf(false) }
    var pinDialog by remember { mutableStateOf(false) }
    val bottom = LocalBottomChromeInset.current + 16.dp
    val serverHasLiveTv by koinInject<org.siloserver.silo.livetv.LiveTvStore>().available.collectAsState()

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { m ->
            snackbar.showSnackbar(resources.getString(m.res, *m.args.toTypedArray()))
        }
    }
    LaunchedEffect(state.refreshing) { if (state.refreshing) viewModel.watchRefreshing() }

    fun play(channel: IptvShownChannel, startAt: Long? = null) {
        navController.navigate(IptvRoutes.livePlayer(channel.channel.sourceId, channel.channel.id, startAt))
    }

    val groupEntries = remember(state.groups, state.sources) { GroupBarModel.groupEntries(state.groups, state.sourceNames) }
    val filter = GroupBarModel.resolve(filterKey, groupEntries)
    val filtered = remember(filter, state.channels, state.favorites, state.recents) {
        GroupBarModel.apply(filter, state.channels, state.favorites, state.recents)
    }
    val enabledSources = state.sources.filter { it.enabled }
    val pastDays = enabledSources.maxOfOrNull { it.config.epgPastDays } ?: 1
    val futureDays = enabledSources.maxOfOrNull { it.config.epgFutureDays } ?: 1

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            // Header: title, multiview, shared actions.
            Row(
                modifier = Modifier.fillMaxWidth().height(TabHeaderRowHeight).padding(horizontal = TopBarEdgeMargin),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(if (serverHasLiveTv) CommonR.string.fork_iptv_tab else CommonR.string.fork_iptv_phone_tabLabel),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = SiloOnSurface,
                    modifier = Modifier.weight(1f),
                )
                val multiview: @Composable () -> Unit = {
                    TopBarIconButton(onClick = { navController.navigate(IptvRoutes.multiview()) }) {
                        Icon(Icons.Outlined.GridView, stringResource(CommonR.string.fork_iptv_player_multiview))
                    }
                }
                headerActions(multiview.takeIf { state.channels.isNotEmpty() })
            }
            // Sub-tabs.
            val tabs = buildList {
                add(LiveTvSubTab.Guide to CommonR.string.fork_iptv_phone_guide)
                add(LiveTvSubTab.Channels to CommonR.string.fork_iptv_player_channels)
                add(LiveTvSubTab.Favorites to CommonR.string.fork_iptv_phone_favorites)
                add(LiveTvSubTab.Recordings to CommonR.string.fork_iptv_rec_channel)
                if (state.movieSources.isNotEmpty()) add(LiveTvSubTab.Movies to CommonR.string.fork_iptv_phone_movies)
                if (state.seriesSources.isNotEmpty()) add(LiveTvSubTab.Series to CommonR.string.fork_iptv_phone_series)
            }
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(tabs, key = { it.first.name }) { (t, label) ->
                    IptvPill(stringResource(label), selected = t == tab, onClick = { viewModel.selectTab(t) })
                }
            }
            // Group bar (Guide and Channels).
            if (tab == LiveTvSubTab.Guide || tab == LiveTvSubTab.Channels) {
                GroupBar(
                    entries = groupEntries,
                    selectedKey = filter.key,
                    showLockToggle = state.hasLockedGroups && state.hasPin,
                    unlocked = state.parentalUnlocked,
                    onSelect = viewModel::selectFilter,
                    onLockToggle = { if (state.parentalUnlocked) viewModel.lock() else pinDialog = true },
                )
            }
            if (tab == LiveTvSubTab.Favorites && state.favorites.size > 1) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { reorderFavorites = !reorderFavorites }) {
                        Icon(Icons.Outlined.SwapVert, null, tint = SiloOnSurface)
                        Text(
                            stringResource(if (reorderFavorites) CommonR.string.fork_iptv_phone_done else CommonR.string.fork_iptv_phone_reorder),
                            color = SiloOnSurface,
                        )
                    }
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val needsChannels = tab == LiveTvSubTab.Guide || tab == LiveTvSubTab.Channels || tab == LiveTvSubTab.Favorites
                when {
                    !state.loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    needsChannels && state.channels.isEmpty() -> LiveTvEmptyState(
                        state = state,
                        onSettings = { navController.navigate(IptvRoutes.SETTINGS) },
                    )
                    else -> when (tab) {
                        LiveTvSubTab.Guide -> if (filtered.isEmpty()) {
                            LiveTvEmptyText(stringResource(CommonR.string.fork_iptv_phone_noChannelsInGroup))
                        } else {
                            LiveTvGuide(
                                channels = filtered,
                                viewModel = viewModel,
                                state = state,
                                recorderState = recorderState,
                                pastDays = pastDays,
                                futureDays = futureDays,
                                bottomPadding = bottom,
                                onPlay = { play(it) },
                                onProgramme = { c, p -> sheet = ProgrammeTarget(c, p) },
                                onToggleFavorite = viewModel::toggleFavorite,
                            )
                        }
                        LiveTvSubTab.Channels -> if (filtered.isEmpty()) {
                            LiveTvEmptyText(stringResource(CommonR.string.fork_iptv_phone_noChannelsInGroup))
                        } else {
                            LiveTvChannelList(
                                channels = filtered,
                                viewModel = viewModel,
                                state = state,
                                recorderState = recorderState,
                                bottomPadding = bottom,
                                onPlay = { play(it) },
                                onNowClick = { c, nn -> nn.now?.let { sheet = ProgrammeTarget(c, it) } },
                            )
                        }
                        LiveTvSubTab.Favorites -> if (state.favorites.isEmpty()) {
                            LiveTvEmptyText(stringResource(CommonR.string.fork_iptv_phone_noFavorites))
                        } else {
                            LiveTvChannelList(
                                channels = state.favorites,
                                viewModel = viewModel,
                                state = state,
                                recorderState = recorderState,
                                bottomPadding = bottom,
                                onPlay = { play(it) },
                                onNowClick = { c, nn -> nn.now?.let { sheet = ProgrammeTarget(c, it) } },
                                reorder = reorderFavorites,
                            )
                        }
                        LiveTvSubTab.Recordings -> LiveTvRecordings(
                            state = state,
                            recorderState = recorderState,
                            viewModel = viewModel,
                            bottomPadding = bottom,
                            onPlayRecording = { navController.navigate(IptvRoutes.recordingPlayer(it.id)) },
                        )
                        LiveTvSubTab.Movies -> LiveTvVod(
                            kind = IptvGroupKind.MOVIE,
                            sources = state.movieSources,
                            repository = repository,
                            bottomPadding = bottom,
                            onOpen = { navController.navigate(it) },
                        )
                        LiveTvSubTab.Series -> LiveTvVod(
                            kind = IptvGroupKind.SERIES,
                            sources = state.seriesSources,
                            repository = repository,
                            bottomPadding = bottom,
                            onOpen = { navController.navigate(it) },
                        )
                    }
                }
            }
        }
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottom),
        )
    }

    sheet?.let { target ->
        ProgrammeSheet(
            target = target,
            state = state,
            viewModel = viewModel,
            onDismiss = { sheet = null },
            onWatch = { channel, startAt ->
                sheet = null
                play(channel, startAt)
            },
        )
    }
    if (pinDialog) {
        IptvPinDialog(
            title = stringResource(CommonR.string.fork_iptv_phone_showLocked),
            onDismiss = { pinDialog = false },
            onPin = { pin ->
                scope.launch {
                    if (viewModel.unlock(pin)) {
                        pinDialog = false
                    } else {
                        snackbar.showSnackbar(resources.getString(CommonR.string.fork_iptv_phone_wrongPin))
                    }
                }
            },
        )
    }
}

@Composable
private fun GroupBar(
    entries: List<GroupBarEntry>,
    selectedKey: String,
    showLockToggle: Boolean,
    unlocked: Boolean,
    onSelect: (String) -> Unit,
    onLockToggle: () -> Unit,
) {
    val listState = rememberLazyListState()
    LazyRow(
        state = listState,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item(key = "all") {
            IptvPill(stringResource(CommonR.string.fork_iptv_phone_all), selectedKey == GroupFilter.All.key, { onSelect(GroupFilter.All.key) }, height = 32.dp)
        }
        item(key = "fav") {
            IptvPill(stringResource(CommonR.string.fork_iptv_phone_favorites), selectedKey == GroupFilter.Favorites.key, { onSelect(GroupFilter.Favorites.key) }, height = 32.dp)
        }
        item(key = "recent") {
            IptvPill(stringResource(CommonR.string.fork_iptv_phone_recents), selectedKey == GroupFilter.Recents.key, { onSelect(GroupFilter.Recents.key) }, height = 32.dp)
        }
        items(entries, key = { it.filter.key }) { e ->
            IptvPill(
                e.label,
                selectedKey == e.filter.key,
                { onSelect(e.filter.key) },
                height = 32.dp,
                icon = if (e.locked) Icons.Outlined.LockOpen else null,
            )
        }
        if (showLockToggle) {
            item(key = "lock") {
                IptvPill(
                    stringResource(if (unlocked) CommonR.string.fork_iptv_phone_lockAgain else CommonR.string.fork_iptv_phone_showLocked),
                    selected = false,
                    onClick = onLockToggle,
                    icon = if (unlocked) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                    height = 32.dp,
                )
            }
        }
    }
}

@Composable
private fun LiveTvEmptyState(state: LiveTvState, onSettings: () -> Unit) {
    val context = LocalContext.current
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(32.dp))
        when {
            state.refreshing -> {
                CircularProgressIndicator()
                Text(stringResource(CommonR.string.fork_iptv_phone_readingChannels), color = SiloOnSurface, textAlign = TextAlign.Center)
            }
            state.allFailed -> {
                Text(stringResource(CommonR.string.fork_iptv_phone_allFailed), color = SiloOnSurface, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                iptvSyncErrorText(context, state.failure)?.let { Text(it, color = IptvDim, textAlign = TextAlign.Center) }
                Button(onClick = onSettings) { Text(stringResource(CommonR.string.fork_iptv_phone_openSettings)) }
            }
            else -> {
                Text(stringResource(CommonR.string.fork_iptv_phone_noChannels), color = SiloOnSurface, textAlign = TextAlign.Center)
                Button(onClick = onSettings) { Text(stringResource(CommonR.string.fork_iptv_phone_openSettings)) }
            }
        }
    }
}

/** Asks for the IPTV PIN (digits, masked). */
@Composable
internal fun IptvPinDialog(
    title: String,
    onDismiss: () -> Unit,
    onPin: (String) -> Unit,
    message: String? = null,
) {
    var pin by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                message?.let { Text(it) }
                OutlinedTextField(
                    value = pin,
                    onValueChange = { v -> pin = v.filter { it.isDigit() }.take(8) },
                    singleLine = true,
                    label = { Text(stringResource(CommonR.string.fork_iptv_phone_pin)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onPin(pin) }, enabled = pin.length >= 4) { Text(stringResource(CommonR.string.fork_iptv_phone_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(CommonR.string.common_cancel)) } },
    )
}
