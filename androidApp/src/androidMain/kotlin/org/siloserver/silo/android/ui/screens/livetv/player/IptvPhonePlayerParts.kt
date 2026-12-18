package org.siloserver.silo.android.ui.screens.livetv.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import coil3.compose.AsyncImage
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvNowNext
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.player.IptvPlayerController
import org.siloserver.silo.common.iptv.ui.IptvGuideText

internal val PhonePanel = Color(0xE6101014)
internal val PhoneDim = Color(0xB3FFFFFF)
internal val PhoneAccent = Color(0xFFE53935)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Full screen like the Silo player: system bars hidden (swipe shows them),
 * landscape while [landscape]; both restored on exit (orientation to
 * UNSPECIFIED, as the Silo player does).
 */
@Composable
internal fun IptvPhoneFullScreen(landscape: Boolean = true) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity, landscape) {
        if (activity == null) return@DisposableEffect onDispose { }
        val window = activity.window
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        insets.hide(WindowInsetsCompat.Type.systemBars())
        insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (landscape) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            insets.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

@Composable
internal fun PhoneLogo(channel: IptvShownChannel?, height: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(width = height * 1.6f, height = height)
            .clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center,
    ) {
        val logo = channel?.channel?.logo
        if (!logo.isNullOrBlank()) {
            AsyncImage(model = logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.padding(3.dp))
        } else {
            Text(channel?.number.orEmpty(), color = PhoneDim, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
internal fun PhoneChannelHead(channel: IptvShownChannel?, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(channel?.number.orEmpty(), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        PhoneLogo(channel, 30.dp)
        Text(
            channel?.channel?.name.orEmpty(),
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun PhoneNowNext(nowNext: IptvNowNext?, compact: Boolean = false, modifier: Modifier = Modifier) {
    val now = nowNext?.now
    val next = nowNext?.next
    Column(modifier) {
        if (now == null) {
            Text(stringResource(CommonR.string.fork_iptv_player_noGuide), color = PhoneDim, fontSize = if (compact) 12.sp else 14.sp)
        } else {
            Text(
                if (compact) now.title else "${now.title}  ·  ${IptvGuideText.span(now)}",
                color = Color.White,
                fontSize = if (compact) 13.sp else 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            LinearProgressIndicator(
                progress = { IptvGuideText.progress(now) },
                modifier = Modifier.fillMaxWidth(if (compact) 0.6f else 1f).height(3.dp),
                color = Color.White,
                trackColor = Color.White.copy(alpha = 0.25f),
            )
        }
        if (next != null) {
            Spacer(Modifier.height(3.dp))
            Text(
                "${stringResource(CommonR.string.fork_iptv_player_next)} · ${IptvGuideText.clock(next.startSec)}  ${next.title}",
                color = PhoneDim,
                fontSize = if (compact) 11.sp else 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Audio or subtitle choice from the stream's own tracks. */
@Composable
internal fun PhoneTrackDialog(type: Int, controller: IptvPlayerController, tracksSerial: Int, onDismiss: () -> Unit) {
    val options = remember(type, tracksSerial) { controller.tracks(type) }
    val off = type == C.TRACK_TYPE_TEXT && controller.subtitlesOff
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(CommonR.string.fork_iptv_player_close)) } },
        title = {
            Text(stringResource(if (type == C.TRACK_TYPE_AUDIO) CommonR.string.fork_iptv_player_audio else CommonR.string.fork_iptv_player_subtitles))
        },
        text = {
            LazyColumn {
                if (type == C.TRACK_TYPE_TEXT) {
                    item {
                        TrackRow(stringResource(CommonR.string.fork_iptv_player_subtitlesOff), off || options.none { it.selected }) {
                            controller.disableSubtitles()
                            onDismiss()
                        }
                    }
                }
                if (options.isEmpty() && type == C.TRACK_TYPE_AUDIO) {
                    item { Text(stringResource(CommonR.string.fork_iptv_player_noTracks)) }
                }
                items(options) { option ->
                    TrackRow(option.label, option.selected && !off) {
                        controller.selectTrack(option)
                        onDismiss()
                    }
                }
            }
        },
    )
}

@Composable
private fun TrackRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(32.dp)) { if (selected) Icon(Icons.Filled.Check, contentDescription = null) }
        Text(label)
    }
}
