package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvError
import org.siloserver.silo.tv.ui.focus.TvObservedFocusResult
import org.siloserver.silo.tv.ui.focus.requestFocusUntilObserved
import org.siloserver.silo.tv.ui.theme.FocusedContainer
import org.siloserver.silo.tv.ui.theme.FocusedContent

/**
 * Opens an IPTV route on TV's outer NavHost (players, source forms, movie and
 * series pages) from anywhere in the shell. [TvIptvAppHost] navigates.
 */
object TvIptvNav {
    private val _requests = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val requests: SharedFlow<String> = _requests.asSharedFlow()

    fun open(route: String) {
        _requests.tryEmit(route)
    }
}

/**
 * Secondary IPTV text (times, hints, now/next lines): the TV theme's readable
 * small body style, never a hand-picked size under the 14sp metadata floor.
 */
internal val IptvSmallText: TextStyle
    @Composable get() = MaterialTheme.typography.bodySmall

/**
 * Moves focus to [target] once its node is attached: frame-paced retries
 * through the shared observed-focus policy ([requestFocusUntilObserved]), so a
 * claim made before the target composed is retried instead of silently lost.
 * True when focus landed.
 */
internal suspend fun claimIptvFocus(maxAttempts: Int = 30, target: () -> FocusRequester): Boolean {
    var landed = false
    val result = requestFocusUntilObserved(
        maxAttempts = maxAttempts,
        awaitAttempt = { withFrameNanos { } },
        requestFocus = { target().requestFocus().also { landed = it } },
        isFocused = { landed },
    )
    return result == TvObservedFocusResult.Focused
}

internal val IptvLiveRed = Color(0xFFE53935)
internal val IptvMuted = Color.White.copy(alpha = 0.62f)
internal val IptvCellBg = Color.White.copy(alpha = 0.07f)
internal val IptvCellNow = Color.White.copy(alpha = 0.13f)

/** A failure as the user reads it (never an address). */
internal fun iptvErrorText(context: android.content.Context, error: IptvError?): String? = when (error) {
    null -> null
    IptvError.LoginRefused -> context.getString(CommonR.string.fork_iptv_player_errorLogin)
    IptvError.Timeout -> context.getString(CommonR.string.fork_iptv_player_errorTimeout)
    is IptvError.Http -> context.getString(CommonR.string.fork_iptv_player_errorHttp, error.status)
    is IptvError.Network -> context.getString(CommonR.string.fork_iptv_player_errorNetwork)
    IptvError.NotJson -> context.getString(CommonR.string.fork_iptv_tv_errorNotJson)
    IptvError.NoChannels -> context.getString(CommonR.string.fork_iptv_tv_errorNoChannels)
    IptvError.FileNotFound -> context.getString(CommonR.string.fork_iptv_tv_errorFile)
    is IptvError.Invalid -> context.getString(CommonR.string.fork_iptv_tv_errorInvalid)
    is IptvError.Unknown -> if (error.detail == "interrupted") {
        context.getString(CommonR.string.fork_iptv_tv_errorInterrupted)
    } else if (error.detail == org.siloserver.silo.common.iptv.IptvRepository.STORAGE_ERROR) {
        context.getString(CommonR.string.fork_iptv_ui_error_storage)
    } else {
        context.getString(CommonR.string.fork_iptv_tv_errorUnknown)
    }
}

@Composable
internal fun rememberIptvErrorText(error: IptvError?): String? {
    val context = LocalContext.current
    return remember(error) { iptvErrorText(context, error) }
}

/** "Today 21:00" style relative time for refresh records (epoch ms). */
internal fun iptvWhen(epochMs: Long?): String? {
    epochMs ?: return null
    return android.text.format.DateUtils.getRelativeTimeSpanString(
        epochMs,
        System.currentTimeMillis(),
        android.text.format.DateUtils.MINUTE_IN_MILLIS,
    ).toString()
}

/**
 * The Live TV list row: Silo's inverted capsule (a white fill with dark text
 * when focused). OK runs [onClick]; holding OK or the Menu key runs
 * [onLongClick] (favourite).
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun TvIptvListRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    height: Dp = 64.dp,
    onFocused: () -> Unit = {},
    content: @Composable RowScope.(focused: Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        interactionSource = interaction,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.05f),
            contentColor = Color.White,
            focusedContainerColor = FocusedContainer,
            focusedContentColor = FocusedContent,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
            .fillMaxWidth()
            .height(height)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .onPreviewKeyEvent { ev ->
                if (onLongClick != null && ev.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                    if (ev.type == KeyEventType.KeyUp) onLongClick()
                    true
                } else {
                    false
                }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) { content(focused) }
    }
}

/** A provider's channel logo (Coil's app loader: no Silo credentials go to other hosts), or the number. */
@Composable
internal fun TvIptvChannelLogo(logo: String?, fallback: String, size: Dp, modifier: Modifier = Modifier, dark: Boolean = false) {
    Box(
        modifier = modifier
            .size(width = size * 1.6f, height = size)
            .clip(RoundedCornerShape(6.dp))
            .background(if (dark) Color.Black.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center,
    ) {
        if (!logo.isNullOrBlank()) {
            AsyncImage(
                model = logo,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.padding(4.dp),
            )
        } else {
            Text(
                text = fallback,
                color = if (dark) FocusedContent.copy(alpha = 0.7f) else IptvMuted,
                style = IptvSmallText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A small red "REC" / dot badge. */
@Composable
internal fun TvIptvRecBadge(modifier: Modifier = Modifier) {
    Box(modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(IptvLiveRed))
}

/** A thin progress bar in the row's colour. */
@Composable
internal fun TvIptvBar(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.height(3.dp).clip(RoundedCornerShape(2.dp)).background(color.copy(alpha = 0.25f))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(3.dp).background(color))
    }
}

/** Section title text inside Live TV and the IPTV pages. */
@Composable
internal fun TvIptvTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = Color.White,
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier,
    )
}
