package org.siloserver.silo.android.ui.screens.livetv.player

import org.siloserver.silo.common.iptv.ui.IptvBackgroundEffect
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import kotlinx.coroutines.delay
import org.koin.compose.viewmodel.koinViewModel
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvNowNext
import org.siloserver.silo.common.iptv.player.IptvLivePlayerViewModel
import org.siloserver.silo.common.iptv.player.IptvLiveStatus
import org.siloserver.silo.common.iptv.player.IptvLiveTimeline
import org.siloserver.silo.common.iptv.player.IptvLiveUiState
import org.siloserver.silo.common.iptv.player.IptvPlaybackState
import org.siloserver.silo.common.iptv.ui.IptvGuideText
import org.siloserver.silo.common.iptv.ui.IptvKeepScreenOn
import org.siloserver.silo.common.iptv.ui.IptvPlayerStrings
import org.siloserver.silo.common.iptv.ui.IptvVideoSurface

/**
 * Phone/tablet IPTV live player: tap toggles the controls, swipe up/down
 * zaps, the list button opens the channel sheet (now/next, mini-guide
 * actions), a seek bar on catch-up channels. Landscape full screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IptvLivePlayerScreen(
    sourceId: String,
    channelId: String,
    startAtEpochMs: Long?,
    onExit: () -> Unit,
    onOpenMultiview: (route: String) -> Unit,
    viewModel: IptvLivePlayerViewModel = koinViewModel(),
) {
    val context = LocalContext.current
    LaunchedEffect(sourceId, channelId) { viewModel.start(sourceId, channelId, startAtEpochMs) }
    val state by viewModel.state.collectAsState()
    val playback by viewModel.controller.state.collectAsState()
    val nowNext by viewModel.nowNext.values.collectAsState()
    var controls by remember { mutableStateOf(true) }
    var sheet by remember { mutableStateOf(false) }
    var trackPicker by remember { mutableStateOf<Int?>(null) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    var timeline by remember { mutableStateOf<IptvLiveTimeline?>(null) }
    val swipePx = with(LocalDensity.current) { 72.dp.toPx() }

    IptvPhoneFullScreen()
    IptvKeepScreenOn(state.status == IptvLiveStatus.PLAYING || state.status == IptvLiveStatus.CONNECTING || state.status == IptvLiveStatus.RECONNECTING)
    // Nothing streams in the background: stop on ON_STOP, resume on ON_START.
    IptvBackgroundEffect(onBackground = viewModel::onBackground, onForeground = viewModel::onForeground)
    LaunchedEffect(Unit) {
        viewModel.messages.collect { Toast.makeText(context, IptvPlayerStrings.message(context, it), Toast.LENGTH_SHORT).show() }
    }
    LaunchedEffect(controls, lastTouch) {
        if (controls && !sheet) {
            delay(5_000)
            controls = false
        }
    }
    LaunchedEffect(controls, state.canTimeShift, state.bannerVisible) {
        while ((controls || state.bannerVisible) && state.canTimeShift) {
            timeline = viewModel.timeline()
            delay(500)
        }
    }
    if (state.status == IptvLiveStatus.NO_CHANNEL || state.status == IptvLiveStatus.LOCKED) {
        androidx.activity.compose.BackHandler { onExit() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(onTap = {
                    controls = !controls
                    lastTouch = System.currentTimeMillis()
                })
            }
            .pointerInput(Unit) {
                var total = 0f
                detectVerticalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = {
                        // Swipe up: next channel; down: previous.
                        if (total <= -swipePx) viewModel.zap(1) else if (total >= swipePx) viewModel.zap(-1)
                    },
                    onVerticalDrag = { _, amount -> total += amount },
                )
            },
    ) {
        IptvVideoSurface(player = viewModel.controller.player, modifier = Modifier.fillMaxSize())

        when (state.status) {
            IptvLiveStatus.LOADING, IptvLiveStatus.CONNECTING, IptvLiveStatus.RECONNECTING ->
                if (playback.phase != IptvPlaybackState.Phase.READY) {
                    PhoneStatus(
                        stringResource(
                            if (state.status == IptvLiveStatus.RECONNECTING) CommonR.string.fork_iptv_player_reconnecting
                            else CommonR.string.fork_iptv_player_tuning,
                        ),
                    )
                }
            IptvLiveStatus.FAILED -> PhoneFailed(
                title = stringResource(CommonR.string.fork_iptv_player_failed),
                detail = IptvPlayerStrings.error(context, state.error)
                    ?: state.errorCode?.let { stringResource(CommonR.string.fork_iptv_player_failedCode, it) },
                onRetry = viewModel::retry,
            )
            IptvLiveStatus.NO_CHANNEL -> PhoneStatus(stringResource(CommonR.string.fork_iptv_player_noChannel), spinner = false)
            IptvLiveStatus.LOCKED -> PhoneStatus(stringResource(CommonR.string.fork_iptv_ui_error_channelLocked), spinner = false)
            IptvLiveStatus.PLAYING -> Unit
        }

        val current = state.channel?.let { nowNext[it.ref] }
        if (controls) {
            LiveControlsPhone(
                state = state,
                nowNext = current,
                timeline = timeline,
                isPlaying = playback.playWhenReady,
                viewModel = viewModel,
                onBack = onExit,
                onSheet = { sheet = true },
                onTracks = { trackPicker = it },
                onMultiview = { viewModel.handOffToMultiview()?.let(onOpenMultiview) },
                onTouch = { lastTouch = System.currentTimeMillis() },
            )
        } else if (state.bannerVisible) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            ) {
                PhoneChannelHead(state.channel)
                Spacer(Modifier.height(6.dp))
                PhoneNowNext(current, modifier = Modifier.fillMaxWidth(0.8f))
            }
        }
    }

    if (sheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { sheet = false }, sheetState = sheetState) {
            ChannelSheet(
                state = state,
                viewModel = viewModel,
                onClose = { sheet = false },
                onControls = {
                    sheet = false
                    controls = true
                },
                onMultiview = { viewModel.handOffToMultiview()?.let(onOpenMultiview) },
            )
        }
    }
    trackPicker?.let { type ->
        PhoneTrackDialog(type, viewModel.controller, playback.tracksSerial) { trackPicker = null }
    }
}

@Composable
internal fun PhoneStatus(text: String, spinner: Boolean = true) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.background(PhonePanel, RoundedCornerShape(12.dp)).padding(horizontal = 22.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (spinner) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.size(32.dp))
                Spacer(Modifier.height(10.dp))
            }
            Text(text, color = Color.White)
        }
    }
}

@Composable
internal fun PhoneFailed(title: String, detail: String?, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.background(PhonePanel, RoundedCornerShape(12.dp)).padding(horizontal = 24.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            detail?.let { Text(it, color = PhoneDim, fontSize = 13.sp) }
            Spacer(Modifier.height(12.dp))
            Button(onClick = onRetry) { Text(stringResource(CommonR.string.fork_iptv_player_tryAgain)) }
        }
    }
}

@Composable
private fun LiveControlsPhone(
    state: IptvLiveUiState,
    nowNext: IptvNowNext?,
    timeline: IptvLiveTimeline?,
    isPlaying: Boolean,
    viewModel: IptvLivePlayerViewModel,
    onBack: () -> Unit,
    onSheet: () -> Unit,
    onTracks: (Int) -> Unit,
    onMultiview: () -> Unit,
    onTouch: () -> Unit,
) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().background(Color(0x66000000))) {
        Row(
            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = Color.White) }
            PhoneChannelHead(state.channel, Modifier.weight(1f))
            IconButton(onClick = { onTouch(); viewModel.toggleFavorite() }) {
                Icon(
                    if (state.isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                    contentDescription = stringResource(CommonR.string.fork_iptv_player_favorite),
                    tint = Color.White,
                )
            }
            IconButton(onClick = onMultiview) {
                Icon(Icons.Filled.GridView, contentDescription = stringResource(CommonR.string.fork_iptv_player_multiview), tint = Color.White)
            }
            IconButton(onClick = onSheet) {
                Icon(Icons.AutoMirrored.Filled.List, contentDescription = stringResource(CommonR.string.fork_iptv_player_channels), tint = Color.White)
            }
        }

        Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.canTimeShift) {
                RoundIcon(Icons.Filled.FastRewind, stringResource(CommonR.string.fork_iptv_player_skipBack)) {
                    onTouch(); viewModel.seekBy(-IptvLivePlayerViewModel.SEEK_STEP_MS)
                }
            }
            RoundIcon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                stringResource(if (isPlaying) CommonR.string.fork_iptv_player_pause else CommonR.string.fork_iptv_player_play),
                big = true,
            ) { onTouch(); viewModel.togglePlayPause() }
            if (state.canTimeShift) {
                RoundIcon(Icons.Filled.FastForward, stringResource(CommonR.string.fork_iptv_player_skipForward)) {
                    onTouch(); viewModel.seekBy(IptvLivePlayerViewModel.SEEK_STEP_MS)
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            PhoneNowNext(nowNext, modifier = Modifier.fillMaxWidth(0.8f))
            if (state.canTimeShift && timeline != null) {
                var dragging by remember { mutableStateOf(false) }
                var dragValue by remember { mutableFloatStateOf(0f) }
                Slider(
                    value = if (dragging) dragValue else timeline.positionFraction,
                    onValueChange = {
                        dragging = true
                        dragValue = it
                        onTouch()
                    },
                    onValueChangeFinished = {
                        dragging = false
                        viewModel.seekToFraction(dragValue)
                    },
                    colors = SliderDefaults.colors(thumbColor = PhoneAccent, activeTrackColor = PhoneAccent),
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(IptvGuideText.clock(timeline.windowStartEpochMs / 1000), color = PhoneDim, fontSize = 12.sp)
                    Spacer(Modifier.weight(1f))
                    Text(IptvGuideText.clock(timeline.positionEpochMs / 1000), color = Color.White, fontSize = 12.sp)
                    Spacer(Modifier.weight(1f))
                    Text(IptvGuideText.clock(timeline.windowEndEpochMs / 1000), color = PhoneDim, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val behind = timeline?.takeIf { !it.isLive }?.behindLiveMs ?: 0L
                if (state.canTimeShift && behind > IptvLivePlayerViewModel.SEEK_STEP_MS / 2) {
                    Text(IptvPlayerStrings.behind(context, behind), color = Color.White, fontSize = 13.sp)
                    PhoneChip(Icons.Filled.PlayArrow, stringResource(CommonR.string.fork_iptv_player_goLive)) { onTouch(); viewModel.goLive() }
                } else {
                    Text(
                        stringResource(CommonR.string.fork_iptv_player_live),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.background(PhoneAccent, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (viewModel.canWatchFromStart()) {
                    PhoneChip(Icons.Filled.Replay, stringResource(CommonR.string.fork_iptv_player_watchFromStart)) { onTouch(); viewModel.watchFromStart() }
                }
                PhoneChip(Icons.Filled.FiberManualRecord, stringResource(CommonR.string.fork_iptv_player_record)) { onTouch(); viewModel.recordNow() }
                PhoneChip(Icons.Filled.Alarm, stringResource(CommonR.string.fork_iptv_player_remind)) { onTouch(); viewModel.remindNext() }
                PhoneChip(Icons.Filled.Audiotrack, stringResource(CommonR.string.fork_iptv_player_audio)) { onTouch(); onTracks(C.TRACK_TYPE_AUDIO) }
                PhoneChip(Icons.Filled.Subtitles, stringResource(CommonR.string.fork_iptv_player_subtitles)) { onTouch(); onTracks(C.TRACK_TYPE_TEXT) }
            }
        }
    }
}

@Composable
internal fun RoundIcon(icon: ImageVector, label: String, big: Boolean = false, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(if (big) 64.dp else 48.dp).background(Color(0x66000000), RoundedCornerShape(50)),
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(if (big) 40.dp else 28.dp))
    }
}

@Composable
internal fun PhoneChip(icon: ImageVector, label: String, onClick: () -> Unit) {
    AssistChip(
        onClick = onClick,
        label = { Text(label, color = Color.White) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp)) },
        colors = AssistChipDefaults.assistChipColors(containerColor = Color(0x80000000)),
    )
}

@Composable
private fun ChannelSheet(
    state: IptvLiveUiState,
    viewModel: IptvLivePlayerViewModel,
    onClose: () -> Unit,
    onControls: () -> Unit,
    onMultiview: () -> Unit,
) {
    val nowNext by viewModel.nowNext.values.collectAsState()
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (state.currentIndex - 2).coerceAtLeast(0))
    val channels = state.channels
    LaunchedEffect(listState, channels) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }.collect { visible ->
            viewModel.loadNowNext(visible.mapNotNull { channels.getOrNull(it)?.ref })
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (viewModel.canWatchFromStart()) {
                TextButton(onClick = { viewModel.watchFromStart(); onClose() }) {
                    Icon(Icons.Filled.Replay, null); Spacer(Modifier.width(6.dp)); Text(stringResource(CommonR.string.fork_iptv_player_watchFromStart))
                }
            }
            TextButton(onClick = { viewModel.recordNow() }) {
                Icon(Icons.Filled.FiberManualRecord, null); Spacer(Modifier.width(6.dp)); Text(stringResource(CommonR.string.fork_iptv_player_record))
            }
            TextButton(onClick = { viewModel.remindNext() }) {
                Icon(Icons.Filled.Alarm, null); Spacer(Modifier.width(6.dp)); Text(stringResource(CommonR.string.fork_iptv_player_remind))
            }
            TextButton(onClick = onMultiview) {
                Icon(Icons.Filled.GridView, null); Spacer(Modifier.width(6.dp)); Text(stringResource(CommonR.string.fork_iptv_player_multiview))
            }
            TextButton(onClick = onControls) {
                Icon(Icons.Filled.Tune, null); Spacer(Modifier.width(6.dp)); Text(stringResource(CommonR.string.fork_iptv_player_controls))
            }
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().height(420.dp)) {
            itemsIndexed(channels, key = { _, c -> "${c.channel.sourceId}\u0000${c.channel.id}" }) { index, channel ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (index == state.currentIndex) Color.White.copy(alpha = 0.08f) else Color.Transparent)
                        .clickable {
                            viewModel.tuneIndex(index)
                            onClose()
                        }
                        .padding(vertical = 8.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(channel.number, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.width(48.dp))
                    PhoneLogo(channel, 26.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(channel.channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        val nn = nowNext[channel.ref]
                        nn?.now?.let {
                            Text(
                                "${IptvGuideText.clock(it.startSec)}  ${it.title}",
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        nn?.next?.let {
                            Text(
                                "${stringResource(CommonR.string.fork_iptv_player_next)} · ${IptvGuideText.clock(it.startSec)}  ${it.title}",
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
