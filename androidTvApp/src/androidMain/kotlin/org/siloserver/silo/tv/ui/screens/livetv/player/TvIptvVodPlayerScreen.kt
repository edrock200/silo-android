package org.siloserver.silo.tv.ui.screens.livetv.player

import org.siloserver.silo.common.iptv.ui.IptvBackgroundEffect
import org.siloserver.silo.tv.ui.screens.livetv.IptvSmallText
import org.siloserver.silo.tv.ui.screens.livetv.claimIptvFocus
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subtitles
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.koin.compose.viewmodel.koinViewModel
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.player.IptvPlaybackState
import org.siloserver.silo.common.iptv.player.IptvVodPlayerViewModel
import org.siloserver.silo.common.iptv.player.IptvVodTarget
import org.siloserver.silo.common.iptv.ui.IptvGuideText
import org.siloserver.silo.common.iptv.ui.IptvKeepScreenOn
import org.siloserver.silo.common.iptv.ui.IptvPlayerStrings
import org.siloserver.silo.common.iptv.ui.IptvVideoSurface
import org.siloserver.silo.tv.ui.components.TvDialogOption
import org.siloserver.silo.tv.ui.components.TvOptionDialog
import org.siloserver.silo.tv.ui.components.TvPrimaryPillButton
import org.siloserver.silo.tv.ui.components.TvSecondaryPillButton
import org.siloserver.silo.tv.ui.screens.player.TvPlayerRemoteKeyBridge

private const val VOD_SKIP_MS = 30_000L

/**
 * IPTV movies, episodes ([IptvVodTarget.Item]) and finished recordings
 * ([IptvVodTarget.Recording]) on TV. Controls hidden: OK plays/pauses,
 * Left/Right skip 30 s, Up/Down/Menu raise the controls; Back exits.
 */
@Composable
fun TvIptvVodPlayerScreen(
    target: IptvVodTarget,
    onExit: () -> Unit,
    viewModel: IptvVodPlayerViewModel = koinViewModel(),
) {
    val context = LocalContext.current
    LaunchedEffect(target) { viewModel.start(target) }
    val state by viewModel.state.collectAsState()
    val playback by viewModel.controller.state.collectAsState()
    var controls by remember { mutableStateOf(false) }
    var trackPicker by remember { mutableStateOf<Int?>(null) }
    var lastInteraction by remember { mutableLongStateOf(0L) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    val rootFocus = remember { FocusRequester() }

    IptvKeepScreenOn(playback.isPlaying || playback.phase == IptvPlaybackState.Phase.BUFFERING)
    // Nothing streams in the background: stop on ON_STOP, resume on ON_START.
    IptvBackgroundEffect(onBackground = viewModel::onBackground, onForeground = viewModel::onForeground)
    LaunchedEffect(state.finished) { if (state.finished) onExit() }
    LaunchedEffect(Unit) {
        while (true) {
            position = viewModel.controller.positionMs
            duration = viewModel.controller.durationMs
            delay(500)
        }
    }
    LaunchedEffect(controls, lastInteraction) {
        if (controls) {
            delay(6_000)
            if (playback.isPlaying) controls = false
        }
    }
    LaunchedEffect(controls, state.showNextPrompt) {
        if (!controls && !state.showNextPrompt) {
            claimIptvFocus { rootFocus }
        }
    }

    val controlsUp by rememberUpdatedState(controls || state.showNextPrompt || trackPicker != null)
    val failed by rememberUpdatedState(state.failed)
    DisposableEffect(viewModel) {
        val consumed = HashSet<Int>()
        val handler: (KeyEvent) -> Boolean = handler@{ event ->
            val code = event.keyCode
            if (event.action != KeyEvent.ACTION_DOWN) return@handler consumed.remove(code)
            lastInteraction = System.currentTimeMillis()
            val taken = when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (event.repeatCount == 0) viewModel.togglePlayPause()
                    true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { viewModel.seekBy(-VOD_SKIP_MS); true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { viewModel.seekBy(VOD_SKIP_MS); true }
                else -> if (controlsUp) {
                    false
                } else {
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            if (event.repeatCount == 0) {
                                if (failed) viewModel.retry() else {
                                    viewModel.togglePlayPause()
                                    controls = true
                                }
                            }
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> { viewModel.seekBy(-VOD_SKIP_MS); true }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> { viewModel.seekBy(VOD_SKIP_MS); true }
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> {
                            if (event.repeatCount == 0) controls = true
                            true
                        }
                        else -> false
                    }
                }
            }
            if (taken) consumed += code
            taken
        }
        TvPlayerRemoteKeyBridge.install(handler, inWatchParty = false)
        onDispose { TvPlayerRemoteKeyBridge.clear(handler) }
    }
    BackHandler(enabled = controls) { controls = false }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .focusable(),
    ) {
        IptvVideoSurface(player = viewModel.controller.player, modifier = Modifier.fillMaxSize(), keepContentOnReset = false)

        if (state.failed) {
            FailedPanel(
                title = stringResource(CommonR.string.fork_iptv_player_vodFailed),
                detail = IptvPlayerStrings.error(context, state.error)
                    ?: state.errorCode?.let { stringResource(CommonR.string.fork_iptv_player_failedCode, it) },
                onRetry = viewModel::retry,
            )
        } else if (state.loading || playback.phase == IptvPlaybackState.Phase.BUFFERING) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.size(48.dp))
            }
        }

        if (controls) {
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                claimIptvFocus { firstFocus }
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                    .padding(start = 56.dp, end = 56.dp, top = 60.dp, bottom = 36.dp),
            ) {
                Text(state.title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                state.subtitle?.let { Text(it, color = IptvDim, fontSize = 16.sp, maxLines = 1) }
                Spacer(Modifier.height(14.dp))
                TvIptvProgress(if (duration > 0) position.toFloat() / duration else 0f, Modifier.fillMaxWidth(), color = IptvAccent)
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text(IptvGuideText.duration(position), color = Color.White, style = IptvSmallText)
                    Spacer(Modifier.weight(1f))
                    Text(IptvGuideText.duration(duration), color = IptvDim, style = IptvSmallText)
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val bump: (() -> Unit) -> () -> Unit = { f -> { lastInteraction = System.currentTimeMillis(); f() } }
                    TvPrimaryPillButton(
                        icon = if (playback.playWhenReady) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        title = stringResource(if (playback.playWhenReady) CommonR.string.fork_iptv_player_pause else CommonR.string.fork_iptv_player_play),
                        onClick = bump(viewModel::togglePlayPause),
                        focusRequester = firstFocus,
                    )
                    TvSecondaryPillButton(Icons.Filled.FastRewind, stringResource(CommonR.string.fork_iptv_player_skipBack), bump { viewModel.seekBy(-VOD_SKIP_MS) })
                    TvSecondaryPillButton(Icons.Filled.FastForward, stringResource(CommonR.string.fork_iptv_player_skipForward), bump { viewModel.seekBy(VOD_SKIP_MS) })
                    TvSecondaryPillButton(Icons.Filled.Audiotrack, stringResource(CommonR.string.fork_iptv_player_audio), { trackPicker = C.TRACK_TYPE_AUDIO })
                    TvSecondaryPillButton(Icons.Filled.Subtitles, stringResource(CommonR.string.fork_iptv_player_subtitles), { trackPicker = C.TRACK_TYPE_TEXT })
                    if (state.nextEpisode != null) {
                        TvSecondaryPillButton(Icons.Filled.SkipNext, stringResource(CommonR.string.fork_iptv_player_nextEpisode), viewModel::playNext)
                    }
                }
            }
        }

        if (state.showNextPrompt && !controls) {
            val next = state.nextEpisode
            val playFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                claimIptvFocus { playFocus }
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(48.dp)
                    .background(IptvPanel, RoundedCornerShape(14.dp))
                    .padding(20.dp),
            ) {
                Text(stringResource(CommonR.string.fork_iptv_player_nextEpisode), color = IptvDim, fontSize = 14.sp)
                next?.let { e ->
                    Text(
                        listOfNotNull("S${e.season}", e.number?.let { "E$it" }, e.title).joinToString(" · "),
                        color = Color.White,
                        fontSize = 18.sp,
                        maxLines = 2,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvPrimaryPillButton(Icons.Filled.SkipNext, stringResource(CommonR.string.fork_iptv_player_playNext), viewModel::playNext, focusRequester = playFocus)
                    TvSecondaryPillButton(Icons.Filled.Close, stringResource(CommonR.string.fork_iptv_player_notNow), viewModel::dismissNextPrompt)
                }
            }
        }
    }

    trackPicker?.let { type ->
        TvTrackPicker(type = type, viewModel = viewModel, tracksSerial = playback.tracksSerial, onDismiss = { trackPicker = null })
    }
}

@Composable
private fun TvTrackPicker(type: Int, viewModel: IptvVodPlayerViewModel, tracksSerial: Int, onDismiss: () -> Unit) {
    val controller = viewModel.controller
    val options = remember(type, tracksSerial) { controller.tracks(type) }
    val off = type == C.TRACK_TYPE_TEXT && controller.subtitlesOff
    TvOptionDialog(
        title = stringResource(if (type == C.TRACK_TYPE_AUDIO) CommonR.string.fork_iptv_player_audio else CommonR.string.fork_iptv_player_subtitles),
        options = buildList {
            if (type == C.TRACK_TYPE_TEXT) {
                add(TvDialogOption("off", stringResource(CommonR.string.fork_iptv_player_subtitlesOff), selected = off || options.none { it.selected }, onClick = {
                    controller.disableSubtitles()
                    onDismiss()
                }))
            }
            if (options.isEmpty() && type == C.TRACK_TYPE_AUDIO) {
                add(TvDialogOption("none", stringResource(CommonR.string.fork_iptv_player_noTracks), enabled = false, onClick = {}))
            }
            options.forEach { option ->
                add(TvDialogOption("${option.groupIndex}:${option.trackIndex}", option.label, selected = option.selected && !off, onClick = {
                    controller.selectTrack(option)
                    onDismiss()
                }))
            }
        },
        onDismiss = onDismiss,
    )
}
