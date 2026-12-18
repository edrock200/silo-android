package org.siloserver.silo.tv.ui.screens.livetv.player

import org.siloserver.silo.common.iptv.ui.IptvBackgroundEffect
import org.siloserver.silo.tv.ui.screens.livetv.IptvSmallText
import org.siloserver.silo.tv.ui.screens.livetv.claimIptvFocus
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.koin.compose.viewmodel.koinViewModel
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.player.IptvLivePlayerViewModel
import org.siloserver.silo.common.iptv.player.IptvLiveStatus
import org.siloserver.silo.common.iptv.player.IptvLiveTimeline
import org.siloserver.silo.common.iptv.player.IptvLiveUiState
import org.siloserver.silo.common.iptv.ui.IptvGuideText
import org.siloserver.silo.common.iptv.ui.IptvKeepScreenOn
import org.siloserver.silo.common.iptv.ui.IptvPlayerStrings
import org.siloserver.silo.common.iptv.ui.IptvVideoSurface
import org.siloserver.silo.tv.ui.components.TvDialogOption
import org.siloserver.silo.tv.ui.components.TvOptionDialog
import org.siloserver.silo.tv.ui.components.TvPrimaryPillButton
import org.siloserver.silo.tv.ui.components.TvSecondaryPillButton
import org.siloserver.silo.tv.ui.screens.player.TvPlayerRemoteKeyBridge

private enum class LiveOverlay { NONE, CONTROLS, MINI_GUIDE }

private const val CONTROLS_IDLE_MS = 7_000L

/**
 * Full-screen IPTV live player for TV. With the controls hidden: Up/Down,
 * Channel±, Page± zap; digits type a number (OK commits); Last or a lone 0
 * recalls the previous channel; Info shows the banner; OK (and Left on a
 * channel without an archive) opens the mini guide; Left/Right seek 30 s in a
 * catch-up window; Menu raises the controls; Back exits (closing an overlay
 * first). Keys arrive through [TvPlayerRemoteKeyBridge] because the video
 * view would otherwise take the first key.
 */
@Composable
fun TvIptvLivePlayerScreen(
    sourceId: String,
    channelId: String,
    startAtEpochMs: Long?,
    onExit: () -> Unit,
    /** Opens the multiview route (`IptvRoutes.multiview(...)`) in place of the player. */
    onOpenMultiview: (route: String) -> Unit,
    viewModel: IptvLivePlayerViewModel = koinViewModel(),
) {
    val context = LocalContext.current
    LaunchedEffect(sourceId, channelId) { viewModel.start(sourceId, channelId, startAtEpochMs) }
    val state by viewModel.state.collectAsState()
    val playback by viewModel.controller.state.collectAsState()
    val nowNext by viewModel.nowNext.values.collectAsState()

    var overlay by remember { mutableStateOf(LiveOverlay.NONE) }
    var trackPicker by remember { mutableStateOf<Int?>(null) }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var timeline by remember { mutableStateOf<IptvLiveTimeline?>(null) }
    val rootFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { Toast.makeText(context, IptvPlayerStrings.message(context, it), Toast.LENGTH_SHORT).show() }
    }
    IptvKeepScreenOn(state.status == IptvLiveStatus.PLAYING || state.status == IptvLiveStatus.CONNECTING || state.status == IptvLiveStatus.RECONNECTING)
    // Nothing streams in the background: stop on ON_STOP, resume on ON_START.
    IptvBackgroundEffect(onBackground = viewModel::onBackground, onForeground = viewModel::onForeground)

    // The seek bar and "behind live" follow the player.
    val showsTime = overlay == LiveOverlay.CONTROLS || state.bannerVisible || state.pendingSeekEpochMs != null
    LaunchedEffect(showsTime, state.canTimeShift) {
        while (showsTime && state.canTimeShift) {
            timeline = viewModel.timeline()
            delay(500)
        }
    }
    LaunchedEffect(state.pendingSeekEpochMs) { if (state.pendingSeekEpochMs != null) timeline = viewModel.timeline() }

    // Controls hide after a while without a key.
    LaunchedEffect(overlay, lastInteraction) {
        if (overlay == LiveOverlay.CONTROLS) {
            delay(CONTROLS_IDLE_MS)
            overlay = LiveOverlay.NONE
        }
    }
    LaunchedEffect(overlay) {
        if (overlay == LiveOverlay.NONE) {
            claimIptvFocus { rootFocus }
        }
    }

    val currentOverlay by rememberUpdatedState(overlay)
    val currentState by rememberUpdatedState(state)
    val pickerOpen by rememberUpdatedState(trackPicker != null)
    DisposableEffect(viewModel) {
        val consumed = HashSet<Int>()
        val handler: (KeyEvent) -> Boolean = handler@{ event ->
            if (pickerOpen) return@handler false
            val code = event.keyCode
            if (event.action != KeyEvent.ACTION_DOWN) return@handler consumed.remove(code)
            lastInteraction = System.currentTimeMillis()
            val taken = handleLiveKey(
                code = code,
                repeat = event.repeatCount,
                overlay = currentOverlay,
                state = currentState,
                viewModel = viewModel,
                setOverlay = { overlay = it },
            )
            if (taken) consumed += code
            taken
        }
        TvPlayerRemoteKeyBridge.install(handler, inWatchParty = false)
        onDispose { TvPlayerRemoteKeyBridge.clear(handler) }
    }
    BackHandler(enabled = overlay != LiveOverlay.NONE) { overlay = LiveOverlay.NONE }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .focusable(),
    ) {
        IptvVideoSurface(player = viewModel.controller.player, modifier = Modifier.fillMaxSize())

        when (state.status) {
            IptvLiveStatus.LOADING, IptvLiveStatus.CONNECTING, IptvLiveStatus.RECONNECTING -> if (playback.phase != org.siloserver.silo.common.iptv.player.IptvPlaybackState.Phase.READY) {
                CenterStatus(
                    text = stringResource(
                        if (state.status == IptvLiveStatus.RECONNECTING) CommonR.string.fork_iptv_player_reconnecting
                        else CommonR.string.fork_iptv_player_tuning,
                    ),
                    spinner = true,
                )
            }
            IptvLiveStatus.FAILED -> FailedPanel(
                title = stringResource(CommonR.string.fork_iptv_player_failed),
                detail = IptvPlayerStrings.error(context, state.error)
                    ?: state.errorCode?.let { stringResource(CommonR.string.fork_iptv_player_failedCode, it) },
                onRetry = viewModel::retry,
            )
            IptvLiveStatus.NO_CHANNEL -> CenterStatus(stringResource(CommonR.string.fork_iptv_player_noChannel), spinner = false)
            IptvLiveStatus.LOCKED -> CenterStatus(stringResource(CommonR.string.fork_iptv_ui_error_channelLocked), spinner = false)
            IptvLiveStatus.PLAYING -> Unit
        }

        if (state.pendingDigits.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(40.dp)
                    .background(IptvPanel, RoundedCornerShape(12.dp))
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.End,
            ) {
                Text(state.pendingDigits, color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Bold)
                state.pendingMatch?.let { Text(it.channel.name, color = IptvDim, fontSize = 16.sp, maxLines = 1) }
            }
        }

        if (overlay == LiveOverlay.NONE && (state.bannerVisible || state.pendingSeekEpochMs != null)) {
            LiveBanner(state, state.channel?.let { nowNext[it.ref] }, timeline, Modifier.align(Alignment.BottomCenter))
        }

        if (overlay == LiveOverlay.CONTROLS) {
            LiveControls(
                state = state,
                nowNext = state.channel?.let { nowNext[it.ref] },
                timeline = timeline,
                isPlaying = playback.playWhenReady,
                viewModel = viewModel,
                onTracks = { trackPicker = it },
                onMiniGuide = { overlay = LiveOverlay.MINI_GUIDE },
                onInteraction = { lastInteraction = System.currentTimeMillis() },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        if (overlay == LiveOverlay.MINI_GUIDE) {
            MiniGuide(
                state = state,
                viewModel = viewModel,
                onClose = { overlay = LiveOverlay.NONE },
                onControls = { overlay = LiveOverlay.CONTROLS },
                onMultiview = { viewModel.handOffToMultiview()?.let(onOpenMultiview) },
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
    }

    trackPicker?.let { type ->
        // Read on open: the list is what the stream offers now.
        val options = remember(type, playback.tracksSerial) { viewModel.controller.tracks(type) }
        val offSelected = type == C.TRACK_TYPE_TEXT && viewModel.controller.subtitlesOff
        TvOptionDialog(
            title = stringResource(if (type == C.TRACK_TYPE_AUDIO) CommonR.string.fork_iptv_player_audio else CommonR.string.fork_iptv_player_subtitles),
            options = buildList {
                if (type == C.TRACK_TYPE_TEXT) {
                    add(
                        TvDialogOption(
                            key = "off",
                            title = stringResource(CommonR.string.fork_iptv_player_subtitlesOff),
                            selected = offSelected || options.none { it.selected },
                            onClick = {
                                viewModel.controller.disableSubtitles()
                                trackPicker = null
                            },
                        ),
                    )
                }
                if (options.isEmpty() && type == C.TRACK_TYPE_AUDIO) {
                    add(TvDialogOption(key = "none", title = stringResource(CommonR.string.fork_iptv_player_noTracks), enabled = false, onClick = {}))
                }
                options.forEach { option ->
                    add(
                        TvDialogOption(
                            key = "${option.groupIndex}:${option.trackIndex}",
                            title = option.label,
                            selected = option.selected && !offSelected,
                            onClick = {
                                viewModel.controller.selectTrack(option)
                                trackPicker = null
                            },
                        ),
                    )
                }
            },
            onDismiss = { trackPicker = null },
        )
    }

    if (state.status == IptvLiveStatus.NO_CHANNEL || state.status == IptvLiveStatus.LOCKED) {
        BackHandler { onExit() }
    }
}

/** The bridge's first look at a key. Returns whether the player took it. */
private fun handleLiveKey(
    code: Int,
    repeat: Int,
    overlay: LiveOverlay,
    state: IptvLiveUiState,
    viewModel: IptvLivePlayerViewModel,
    setOverlay: (LiveOverlay) -> Unit,
): Boolean {
    val digit = when (code) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> code - KeyEvent.KEYCODE_0
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> code - KeyEvent.KEYCODE_NUMPAD_0
        else -> null
    }
    // Media keys work in every state.
    when (code) {
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
            if (repeat == 0) viewModel.togglePlayPause()
            return true
        }
        KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
            if (state.canTimeShift) {
                viewModel.seekBy(if (code == KeyEvent.KEYCODE_MEDIA_REWIND) -IptvLivePlayerViewModel.SEEK_STEP_MS else IptvLivePlayerViewModel.SEEK_STEP_MS)
            }
            return true
        }
    }
    if (overlay == LiveOverlay.MINI_GUIDE) return false
    // With the controls up, only numbers and channel keys are the player's.
    when {
        digit != null -> {
            if (repeat == 0) viewModel.digit(digit)
            return true
        }
        code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_PAGE_UP -> {
            viewModel.zap(1)
            return true
        }
        code == KeyEvent.KEYCODE_CHANNEL_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN -> {
            viewModel.zap(-1)
            return true
        }
        code == KeyEvent.KEYCODE_LAST_CHANNEL -> {
            if (repeat == 0) viewModel.recall()
            return true
        }
        code == KeyEvent.KEYCODE_MENU -> {
            if (repeat == 0) setOverlay(if (overlay == LiveOverlay.CONTROLS) LiveOverlay.NONE else LiveOverlay.CONTROLS)
            return true
        }
    }
    if (overlay == LiveOverlay.CONTROLS) return false
    return when (code) {
        KeyEvent.KEYCODE_DPAD_UP -> {
            viewModel.zap(1)
            true
        }
        KeyEvent.KEYCODE_DPAD_DOWN -> {
            viewModel.zap(-1)
            true
        }
        KeyEvent.KEYCODE_INFO -> {
            if (repeat == 0) viewModel.toggleBanner()
            true
        }
        KeyEvent.KEYCODE_GUIDE -> {
            if (repeat == 0) setOverlay(LiveOverlay.MINI_GUIDE)
            true
        }
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
            if (repeat == 0 && !viewModel.commitDigits()) {
                if (state.status == IptvLiveStatus.FAILED) viewModel.retry() else setOverlay(LiveOverlay.MINI_GUIDE)
            }
            true
        }
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            if (state.canTimeShift) viewModel.seekBy(-IptvLivePlayerViewModel.SEEK_STEP_MS)
            else if (repeat == 0) setOverlay(LiveOverlay.MINI_GUIDE)
            true
        }
        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            if (state.canTimeShift) viewModel.seekBy(IptvLivePlayerViewModel.SEEK_STEP_MS)
            else if (repeat == 0) viewModel.showBanner()
            true
        }
        KeyEvent.KEYCODE_BACK -> {
            if (state.pendingDigits.isNotEmpty()) {
                viewModel.cancelDigits()
                true
            } else {
                false
            }
        }
        else -> false
    }
}

@Composable
private fun CenterStatus(text: String, spinner: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .background(IptvPanel, RoundedCornerShape(14.dp))
                .padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (spinner) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(12.dp))
            }
            Text(text, color = Color.White, fontSize = 18.sp)
        }
    }
}

@Composable
internal fun FailedPanel(title: String, detail: String?, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .background(IptvPanel, RoundedCornerShape(14.dp))
                .padding(horizontal = 32.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            detail?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = IptvDim, fontSize = 15.sp)
            }
            Spacer(Modifier.height(18.dp))
            TvPrimaryPillButton(icon = Icons.Filled.Replay, title = stringResource(CommonR.string.fork_iptv_player_tryAgain), onClick = onRetry)
        }
    }
}

/** "LIVE" or "12:30 behind live" for the banner and controls. */
@Composable
private fun LiveLabel(state: IptvLiveUiState, timeline: IptvLiveTimeline?) {
    val context = LocalContext.current
    val behind = timeline?.takeIf { !it.isLive || state.pendingSeekEpochMs != null }?.behindLiveMs ?: 0L
    if (behind > IptvLivePlayerViewModel.SEEK_STEP_MS / 2) {
        Text(IptvPlayerStrings.behind(context, behind), color = Color.White, fontSize = 15.sp)
    } else {
        Text(
            stringResource(CommonR.string.fork_iptv_player_live),
            color = Color.White,
            style = IptvSmallText,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .background(IptvAccent, RoundedCornerShape(4.dp))
                .padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun SeekBar(timeline: IptvLiveTimeline) {
    Column(Modifier.fillMaxWidth()) {
        TvIptvProgress(timeline.positionFraction, Modifier.fillMaxWidth(), color = IptvAccent)
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth()) {
            Text(IptvGuideText.clock(timeline.windowStartEpochMs / 1000), color = IptvDim, style = IptvSmallText)
            Spacer(Modifier.weight(1f))
            Text(IptvGuideText.clock(timeline.positionEpochMs / 1000), color = Color.White, style = IptvSmallText)
            Spacer(Modifier.weight(1f))
            Text(IptvGuideText.clock(timeline.windowEndEpochMs / 1000), color = IptvDim, style = IptvSmallText)
        }
    }
}

private val BottomScrim = Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))

@Composable
private fun LiveBanner(state: IptvLiveUiState, nowNext: org.siloserver.silo.common.iptv.IptvNowNext?, timeline: IptvLiveTimeline?, modifier: Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(BottomScrim)
            .padding(start = 56.dp, end = 56.dp, top = 60.dp, bottom = 36.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvIptvChannelHead(state.channel, logoSize = 40.dp, nameSize = 24, modifier = Modifier.weight(1f))
            LiveLabel(state, timeline)
        }
        Spacer(Modifier.height(10.dp))
        TvIptvNowNextLines(nowNext, Modifier.fillMaxWidth(0.7f))
        if (state.canTimeShift && timeline != null && (state.pendingSeekEpochMs != null || !state.isLive)) {
            Spacer(Modifier.height(12.dp))
            SeekBar(timeline)
        }
    }
}

@Composable
private fun LiveControls(
    state: IptvLiveUiState,
    nowNext: org.siloserver.silo.common.iptv.IptvNowNext?,
    timeline: IptvLiveTimeline?,
    isPlaying: Boolean,
    viewModel: IptvLivePlayerViewModel,
    onTracks: (Int) -> Unit,
    onMiniGuide: () -> Unit,
    onInteraction: () -> Unit,
    modifier: Modifier,
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        claimIptvFocus { firstFocus }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(BottomScrim)
            .padding(start = 56.dp, end = 56.dp, top = 60.dp, bottom = 36.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvIptvChannelHead(state.channel, logoSize = 40.dp, nameSize = 24, modifier = Modifier.weight(1f))
            LiveLabel(state, timeline)
        }
        Spacer(Modifier.height(8.dp))
        TvIptvNowNextLines(nowNext, Modifier.fillMaxWidth(0.7f))
        if (state.canTimeShift && timeline != null) {
            Spacer(Modifier.height(12.dp))
            SeekBar(timeline)
        }
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val act: (() -> Unit) -> () -> Unit = { f -> { onInteraction(); f() } }
            TvPrimaryPillButton(
                icon = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                title = stringResource(if (isPlaying) CommonR.string.fork_iptv_player_pause else CommonR.string.fork_iptv_player_play),
                onClick = act(viewModel::togglePlayPause),
                focusRequester = firstFocus,
            )
            if (state.canTimeShift) {
                TvSecondaryPillButton(Icons.Filled.FastRewind, stringResource(CommonR.string.fork_iptv_player_skipBack), act { viewModel.seekBy(-IptvLivePlayerViewModel.SEEK_STEP_MS) })
                TvSecondaryPillButton(Icons.Filled.FastForward, stringResource(CommonR.string.fork_iptv_player_skipForward), act { viewModel.seekBy(IptvLivePlayerViewModel.SEEK_STEP_MS) })
                if (!state.isLive || state.pendingSeekEpochMs != null) {
                    TvSecondaryPillButton(Icons.Filled.SkipNext, stringResource(CommonR.string.fork_iptv_player_goLive), act(viewModel::goLive))
                }
            }
            TvSecondaryPillButton(Icons.Filled.Audiotrack, stringResource(CommonR.string.fork_iptv_player_audio), act { onTracks(C.TRACK_TYPE_AUDIO) })
            TvSecondaryPillButton(Icons.Filled.Subtitles, stringResource(CommonR.string.fork_iptv_player_subtitles), act { onTracks(C.TRACK_TYPE_TEXT) })
            TvSecondaryPillButton(Icons.AutoMirrored.Filled.List, stringResource(CommonR.string.fork_iptv_player_channels), act(onMiniGuide))
            TvSecondaryPillButton(
                if (state.isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                stringResource(CommonR.string.fork_iptv_player_favorite),
                act(viewModel::toggleFavorite),
            )
        }
    }
}

@Composable
private fun MiniGuide(
    state: IptvLiveUiState,
    viewModel: IptvLivePlayerViewModel,
    onClose: () -> Unit,
    onControls: () -> Unit,
    onMultiview: () -> Unit,
    modifier: Modifier,
) {
    val nowNext by viewModel.nowNext.values.collectAsState()
    val channels = state.channels
    val listState = rememberLazyListState()
    val currentFocus = remember { FocusRequester() }
    val firstAction = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        val index = state.currentIndex.coerceAtLeast(0)
        runCatching { listState.scrollToItem((index - 3).coerceAtLeast(0)) }
        // The tuned channel's row, else (scrolled out of composition) the first action.
        if (!claimIptvFocus(maxAttempts = 6) { currentFocus }) claimIptvFocus { firstAction }
    }
    LaunchedEffect(listState, channels) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }.collect { visible ->
            viewModel.loadNowNext(visible.mapNotNull { channels.getOrNull(it)?.ref })
        }
    }
    Column(
        modifier = modifier
            .width(640.dp)
            .fillMaxHeight()
            .background(IptvPanel)
            .padding(start = 32.dp, end = 20.dp, top = 28.dp, bottom = 16.dp),
    ) {
        TvIptvChannelHead(state.channel, logoSize = 32.dp, nameSize = 20)
        Spacer(Modifier.height(6.dp))
        TvIptvNowNextLines(state.channel?.let { nowNext[it.ref] }, compact = false)
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (viewModel.canWatchFromStart()) {
                TvSecondaryPillButton(Icons.Filled.Replay, stringResource(CommonR.string.fork_iptv_player_watchFromStart), {
                    viewModel.watchFromStart()
                    onClose()
                }, focusRequester = firstAction)
            }
            TvSecondaryPillButton(
                Icons.Filled.FiberManualRecord,
                stringResource(CommonR.string.fork_iptv_player_record),
                { viewModel.recordNow() },
                focusRequester = if (viewModel.canWatchFromStart()) null else firstAction,
            )
            TvSecondaryPillButton(Icons.Filled.Alarm, stringResource(CommonR.string.fork_iptv_player_remind), { viewModel.remindNext() })
            TvSecondaryPillButton(Icons.Filled.GridView, stringResource(CommonR.string.fork_iptv_player_multiview), onMultiview)
            TvSecondaryPillButton(Icons.Filled.Tune, stringResource(CommonR.string.fork_iptv_player_controls), onControls)
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f)) {
            itemsIndexed(channels, key = { _, c -> "${c.channel.sourceId}\u0000${c.channel.id}" }) { index, channel ->
                TvIptvRow(
                    onClick = {
                        viewModel.tuneIndex(index)
                        onClose()
                    },
                    selected = index == state.currentIndex,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .then(if (index == state.currentIndex) Modifier.focusRequester(currentFocus) else Modifier),
                ) {
                    Text(
                        channel.number,
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.width(52.dp),
                    )
                    TvIptvLogo(channel, 28.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            channel.channel.name,
                            color = Color.White,
                            fontSize = 16.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TvIptvNowNextLines(nowNext[channel.ref], compact = true)
                    }
                }
            }
        }
    }
}
