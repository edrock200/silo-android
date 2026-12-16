package org.siloserver.silo.android.ui.screens.livetv

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.siloserver.silo.android.ui.theme.SiloBackground
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.android.ui.theme.SiloSecondaryText
import org.siloserver.silo.android.ui.theme.SiloSurfaceContainerHigh
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvError

/**
 * Navigation requests from IPTV pieces that live inside upstream screens
 * without a NavController (Home's favourites row, Search's sections).
 * [IptvPhoneHost] collects them in AppNavigation and navigates.
 */
object IptvPhoneNav {
    private val _routes = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val routes: SharedFlow<String> = _routes.asSharedFlow()

    fun open(route: String) {
        _routes.tryEmit(route)
    }
}

/**
 * The model handed to Coil for a channel logo or VOD poster (a third-party
 * address). One place, so the loader can change (e.g. to a dedicated IPTV
 * image loader) without touching the screens.
 */
internal fun iptvLogoModel(url: String?): Any? = url?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }

/**
 * A channel logo (or VOD artwork) with a text fallback when there is none or
 * it fails to load. Uses Coil with the app's default image loader.
 */
@Composable
internal fun IptvLogo(
    url: String?,
    fallback: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    fallbackSize: Dp = 14.dp,
) {
    val model = iptvLogoModel(url)
    var failed by remember(model) { mutableStateOf(false) }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (model == null || failed) {
            Text(
                text = initialsOf(fallback),
                color = SiloSecondaryText,
                fontSize = fallbackSize.value.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        } else {
            AsyncImage(
                model = model,
                contentDescription = null,
                contentScale = contentScale,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Up to two initials of a channel name ("BBC One" → "BO"). */
internal fun initialsOf(name: String): String {
    val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(2).uppercase()
        else -> (words[0].take(1) + words[1].take(1)).uppercase()
    }
}

/** A selectable capsule like For You's Watchlist/Favorites pills. */
@Composable
internal fun IptvPill(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    height: Dp = 36.dp,
) {
    OutlinedButton(
        onClick = onClick,
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 14.dp),
        border = BorderStroke(1.5.dp, Color.White.copy(alpha = if (selected) 0.70f else 0.30f)),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = if (selected) SiloBackground else SiloOnSurface,
            containerColor = if (selected) SiloOnSurface.copy(alpha = 0.96f) else Color.Transparent,
        ),
        modifier = modifier
            .height(height)
            .semantics { this.selected = selected },
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A small rounded tile behind a logo. */
internal fun Modifier.iptvLogoTile(radius: Dp = 8.dp): Modifier =
    this.clip(RoundedCornerShape(radius)).background(SiloSurfaceContainerHigh)

/** The user-facing text of an IPTV failure (never carries an address). */
internal fun iptvErrorText(context: Context, error: IptvError): String = when (error) {
    IptvError.LoginRefused -> context.getString(CommonR.string.fork_iptv_phone_errorLogin)
    IptvError.Timeout -> context.getString(CommonR.string.fork_iptv_phone_errorTimeout)
    IptvError.NotJson -> context.getString(CommonR.string.fork_iptv_phone_errorNotJson)
    IptvError.NoChannels -> context.getString(CommonR.string.fork_iptv_phone_errorNoChannels)
    IptvError.FileNotFound -> context.getString(CommonR.string.fork_iptv_phone_errorFile)
    is IptvError.Http -> context.getString(CommonR.string.fork_iptv_phone_errorHttp, error.status)
    is IptvError.Network -> context.getString(CommonR.string.fork_iptv_phone_errorNetwork)
    is IptvError.Invalid -> when (error.reason) {
        "name" -> context.getString(CommonR.string.fork_iptv_phone_errorName)
        "playlist address" -> context.getString(CommonR.string.fork_iptv_phone_errorAddress)
        "playlist file" -> context.getString(CommonR.string.fork_iptv_phone_errorPickFile)
        "xtream login" -> context.getString(CommonR.string.fork_iptv_phone_errorXtreamFields)
        "no active profile" -> context.getString(CommonR.string.fork_iptv_phone_errorNoProfile)
        else -> context.getString(CommonR.string.fork_iptv_phone_errorGeneric)
    }
    is IptvError.Unknown -> if (error.detail == "interrupted") {
        context.getString(CommonR.string.fork_iptv_phone_errorInterrupted)
    } else if (error.detail == org.siloserver.silo.common.iptv.IptvRepository.STORAGE_ERROR) {
        context.getString(CommonR.string.fork_iptv_ui_error_storage)
    } else {
        context.getString(CommonR.string.fork_iptv_phone_errorGeneric)
    }
}

/** A stored refresh message (sync record / status) as text. */
internal fun iptvSyncErrorText(context: Context, message: String?): String? =
    IptvError.fromMessage(message)?.let { iptvErrorText(context, it) }

@Composable
internal fun rememberIptvErrorText(error: IptvError?): String? {
    val context = LocalContext.current
    return remember(error) { error?.let { iptvErrorText(context, it) } }
}

/** "5 minutes ago" for an epoch-ms time. */
internal fun relativeTime(epochMs: Long, nowMs: Long = System.currentTimeMillis()): String =
    DateUtils.getRelativeTimeSpanString(epochMs, nowMs, DateUtils.MINUTE_IN_MILLIS).toString()

/** "1.2 GB" style size. */
internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var i = 0
    while (value >= 1024 && i < units.lastIndex) {
        value /= 1024
        i++
    }
    return if (value >= 100) "%.0f %s".format(value, units[i]) else "%.1f %s".format(value, units[i])
}

/** Secondary text colour shortcut. */
internal val IptvDim = SiloSecondaryText
