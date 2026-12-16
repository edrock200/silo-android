package org.siloserver.silo.android.ui.screens.livetv.player

import org.siloserver.silo.common.iptv.ui.IptvBackgroundEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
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

private const val VOD_SKIP_MS = 30_000L

/** Phone/tablet player for IPTV movies, episodes and finished recordings. */
@Composable
fun IptvVodPlayerScreen(
    target: IptvVodTarget,
    onExit: () -> Unit,
    viewModel: IptvVodPlayerViewModel = koinViewModel(),
) {
    val context = LocalContext.current
    LaunchedEffect(target) { viewModel.start(target) }
    val state by viewModel.state.collectAsState()
    val playback by viewModel.controller.state.collectAsState()
    var controls by remember { mutableStateOf(true) }
    var trackPicker by remember { mutableStateOf<Int?>(null) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }

    IptvPhoneFullScreen()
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
    LaunchedEffect(controls, lastTouch) {
        if (controls) {
            delay(5_000)
            if (playback.isPlaying) controls = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures(onTap = { controls = !controls; lastTouch = System.currentTimeMillis() }) },
    ) {
        IptvVideoSurface(player = viewModel.controller.player, modifier = Modifier.fillMaxSize(), keepContentOnReset = false)
        if (state.failed) {
            PhoneFailed(
                title = stringResource(CommonR.string.fork_iptv_player_vodFailed),
                detail = IptvPlayerStrings.error(context, state.error)
                    ?: state.errorCode?.let { stringResource(CommonR.string.fork_iptv_player_failedCode, it) },
                onRetry = viewModel::retry,
            )
        } else if (state.loading || playback.phase == IptvPlaybackState.Phase.BUFFERING) {
            PhoneStatus("", spinner = true)
        }

        if (controls) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000))) {
                Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onExit) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        Text(state.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        state.subtitle?.let { Text(it, color = PhoneDim, fontSize = 13.sp, maxLines = 1) }
                    }
                    IconButton(onClick = { trackPicker = C.TRACK_TYPE_AUDIO }) {
                        Icon(Icons.Filled.Audiotrack, contentDescription = stringResource(CommonR.string.fork_iptv_player_audio), tint = Color.White)
                    }
                    IconButton(onClick = { trackPicker = C.TRACK_TYPE_TEXT }) {
                        Icon(Icons.Filled.Subtitles, contentDescription = stringResource(CommonR.string.fork_iptv_player_subtitles), tint = Color.White)
                    }
                    if (state.nextEpisode != null) {
                        IconButton(onClick = viewModel::playNext) {
                            Icon(Icons.Filled.SkipNext, contentDescription = stringResource(CommonR.string.fork_iptv_player_nextEpisode), tint = Color.White)
                        }
                    }
                }
                Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundIcon(Icons.Filled.FastRewind, stringResource(CommonR.string.fork_iptv_player_skipBack)) {
                        lastTouch = System.currentTimeMillis(); viewModel.seekBy(-VOD_SKIP_MS)
                    }
                    RoundIcon(
                        if (playback.playWhenReady) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        stringResource(if (playback.playWhenReady) CommonR.string.fork_iptv_player_pause else CommonR.string.fork_iptv_player_play),
                        big = true,
                    ) { lastTouch = System.currentTimeMillis(); viewModel.togglePlayPause() }
                    RoundIcon(Icons.Filled.FastForward, stringResource(CommonR.string.fork_iptv_player_skipForward)) {
                        lastTouch = System.currentTimeMillis(); viewModel.seekBy(VOD_SKIP_MS)
                    }
                }
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    var dragging by remember { mutableStateOf(false) }
                    var dragValue by remember { mutableFloatStateOf(0f) }
                    Slider(
                        value = if (dragging) dragValue else if (duration > 0) position.toFloat() / duration else 0f,
                        onValueChange = {
                            dragging = true
                            dragValue = it
                            lastTouch = System.currentTimeMillis()
                        },
                        onValueChangeFinished = {
                            dragging = false
                            if (duration > 0) viewModel.controller.seekTo((dragValue * duration).toLong())
                        },
                        colors = SliderDefaults.colors(thumbColor = PhoneAccent, activeTrackColor = PhoneAccent),
                    )
                    Row(Modifier.fillMaxWidth()) {
                        Text(IptvGuideText.duration(position), color = Color.White, fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        Text(IptvGuideText.duration(duration), color = PhoneDim, fontSize = 12.sp)
                    }
                }
            }
        }

        if (state.showNextPrompt) {
            Column(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(24.dp)
                    .background(PhonePanel, RoundedCornerShape(12.dp))
                    .padding(16.dp),
            ) {
                Text(stringResource(CommonR.string.fork_iptv_player_nextEpisode), color = PhoneDim, fontSize = 13.sp)
                state.nextEpisode?.let { e ->
                    Text(listOfNotNull("S${e.season}", e.number?.let { "E$it" }, e.title).joinToString(" · "), color = Color.White, maxLines = 2)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::playNext) { Text(stringResource(CommonR.string.fork_iptv_player_playNext)) }
                    TextButton(onClick = viewModel::dismissNextPrompt) { Text(stringResource(CommonR.string.fork_iptv_player_notNow), color = Color.White) }
                }
            }
        }
    }
    trackPicker?.let { type -> PhoneTrackDialog(type, viewModel.controller, playback.tracksSerial) { trackPicker = null } }
}
