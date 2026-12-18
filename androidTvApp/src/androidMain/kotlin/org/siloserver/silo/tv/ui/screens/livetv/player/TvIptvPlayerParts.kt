package org.siloserver.silo.tv.ui.screens.livetv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvNowNext
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.ui.IptvGuideText

internal val IptvPanel = Color(0xEE101014)
internal val IptvDim = Color(0xB3FFFFFF)
internal val IptvAccent = Color(0xFFE53935)

/** A D-pad focusable row: white outline and tint while focused. */
@Composable
internal fun TvIptvRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(
                when {
                    focused -> Color.White.copy(alpha = 0.20f)
                    selected -> Color.White.copy(alpha = 0.08f)
                    else -> Color.Transparent
                },
            )
            .border(if (focused) 2.dp else 0.dp, if (focused) Color.White else Color.Transparent, shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** The channel's logo (or its number on a dark tile). Logos come from the provider: no Silo credentials. */
@Composable
internal fun TvIptvLogo(channel: IptvShownChannel?, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(width = size * 1.6f, height = size)
            .clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center,
    ) {
        val logo = channel?.channel?.logo
        if (!logo.isNullOrBlank()) {
            AsyncImage(
                model = logo,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.padding(4.dp),
            )
        } else {
            Text(
                text = channel?.number.orEmpty(),
                color = IptvDim,
                fontSize = 14.sp,
                maxLines = 1,
            )
        }
    }
}

/** A thin progress bar. */
@Composable
internal fun TvIptvProgress(fraction: Float, modifier: Modifier = Modifier, color: Color = Color.White) {
    Box(
        modifier = modifier
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color.White.copy(alpha = 0.25f)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(4.dp)
                .background(color),
        )
    }
}

/** Now (title, times, progress) and next lines of a channel. */
@Composable
internal fun TvIptvNowNextLines(nowNext: IptvNowNext?, modifier: Modifier = Modifier, compact: Boolean = false) {
    val now = nowNext?.now
    val next = nowNext?.next
    Column(modifier) {
        if (now == null) {
            Text(stringResource(CommonR.string.fork_iptv_player_noGuide), color = IptvDim, fontSize = if (compact) 13.sp else 16.sp)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = now.title,
                    color = Color.White,
                    fontSize = if (compact) 14.sp else 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!compact) {
                    Spacer(Modifier.width(12.dp))
                    Text(IptvGuideText.span(now), color = IptvDim, fontSize = 15.sp, maxLines = 1)
                }
            }
            if (!compact) {
                IptvGuideText.episodeLabel(now)?.let { Text(it, color = IptvDim, fontSize = 14.sp, maxLines = 1) }
            }
            Spacer(Modifier.height(4.dp))
            TvIptvProgress(IptvGuideText.progress(now), Modifier.fillMaxWidth(if (compact) 0.6f else 1f))
        }
        if (next != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${stringResource(CommonR.string.fork_iptv_player_next)} · ${IptvGuideText.clock(next.startSec)}  ${next.title}",
                color = IptvDim,
                fontSize = if (compact) 12.sp else 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Number, logo, name: the head of the banner and the mini guide rows. */
@Composable
internal fun TvIptvChannelHead(channel: IptvShownChannel?, logoSize: Dp, nameSize: Int, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = channel?.number.orEmpty(),
            color = Color.White,
            fontSize = nameSize.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        TvIptvLogo(channel, logoSize)
        Text(
            text = channel?.channel?.name.orEmpty(),
            color = Color.White,
            fontSize = nameSize.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
