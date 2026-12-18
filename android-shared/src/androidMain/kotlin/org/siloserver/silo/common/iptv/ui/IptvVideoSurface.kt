package org.siloserver.silo.common.iptv.ui

import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/**
 * The IPTV video: a controller-less, non-focusable [PlayerView] bound to
 * [player] (null shows black). Subtitles of the stream (CEA-608, DVB) render
 * in its subtitle view. Keys never reach it, so the screen's own key handling
 * (TV: `TvPlayerRemoteKeyBridge`) stays in charge.
 */
@OptIn(UnstableApi::class)
@Composable
fun IptvVideoSurface(
    player: Player?,
    modifier: Modifier = Modifier,
    /** `AspectRatioFrameLayout.RESIZE_MODE_*`. */
    resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT,
    /** Keep the last frame while the next channel starts. */
    keepContentOnReset: Boolean = true,
) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            PlayerView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                useController = false
                isFocusable = false
                isFocusableInTouchMode = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                setKeepContentOnPlayerReset(keepContentOnReset)
                setBackgroundColor(android.graphics.Color.BLACK)
            }
        },
        update = { view ->
            if (view.player !== player) view.player = player
            view.resizeMode = resizeMode
        },
        onRelease = { view -> view.player = null },
    )
}

/** Keeps the screen on while [enabled] (video playing or buffering). */
@Composable
fun IptvKeepScreenOn(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        view.keepScreenOn = enabled
        onDispose { view.keepScreenOn = false }
    }
}
