package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import org.siloserver.silo.android.ui.theme.SiloOnSurface
import org.siloserver.silo.android.ui.navigation.OnTabReselected
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvNowNext
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.record.IptvRecorderState
import org.siloserver.silo.common.iptv.ui.IptvGuideText

internal val FavoriteYellow = Color(0xFFFFC107)

/**
 * Channel list (Channels tab, and Favorites in saved order). Tap plays,
 * long-press or the star toggles the favourite; with [reorder] each row gets
 * up/down buttons.
 */
@Composable
internal fun LiveTvChannelList(
    channels: List<IptvShownChannel>,
    viewModel: LiveTvViewModel,
    state: LiveTvState,
    recorderState: IptvRecorderState,
    bottomPadding: Dp,
    onPlay: (IptvShownChannel) -> Unit,
    onNowClick: (IptvShownChannel, IptvNowNext) -> Unit,
    reorder: Boolean = false,
) {
    val listState = rememberLazyListState()
    OnTabReselected { listState.animateScrollToItem(0) }
    val current by rememberUpdatedState(channels)
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo.visibleItemsInfo
            (info.firstOrNull()?.index ?: 0) to (info.lastOrNull()?.index ?: 0)
        }.distinctUntilChanged().collect { (first, last) ->
            val list = current
            if (list.isEmpty()) return@collect
            val from = first.coerceIn(0, list.lastIndex)
            val to = (last + 6).coerceIn(from, list.lastIndex)
            viewModel.loadNowNext(list.subList(from, to + 1).map { it.ref })
        }
    }
    LaunchedEffect(channels) {
        viewModel.loadNowNext(channels.take(20).map { it.ref })
    }
    val nowSec = rememberNowSec()
    val favorites = state.favoriteRefs
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomPadding),
    ) {
        itemsIndexed(channels, key = { _, c -> "${c.channel.sourceId}\u0000${c.channel.id}" }) { index, channel ->
            ChannelRow(
                channel = channel,
                nowNext = viewModel.nowNext[channel.ref],
                nowSec = nowSec,
                favorite = channel.ref in favorites,
                recording = recorderState.isRecordingChannel(channel.channel.sourceId, channel.channel.id),
                onClick = { onPlay(channel) },
                onLongClick = { viewModel.toggleFavorite(channel) },
                onNowClick = { nn -> onNowClick(channel, nn) },
                trailing = {
                    if (reorder) {
                        IconButton(onClick = { viewModel.moveFavorite(index, -1) }, enabled = index > 0) {
                            Icon(Icons.Filled.KeyboardArrowUp, stringResource(CommonR.string.fork_iptv_phone_moveUp), tint = SiloOnSurface)
                        }
                        IconButton(onClick = { viewModel.moveFavorite(index, 1) }, enabled = index < channels.lastIndex) {
                            Icon(Icons.Filled.KeyboardArrowDown, stringResource(CommonR.string.fork_iptv_phone_moveDown), tint = SiloOnSurface)
                        }
                    } else {
                        IconButton(onClick = { viewModel.toggleFavorite(channel) }) {
                            val fav = channel.ref in favorites
                            Icon(
                                if (fav) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                contentDescription = stringResource(CommonR.string.fork_iptv_player_favorite),
                                tint = if (fav) FavoriteYellow else IptvDim,
                            )
                        }
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChannelRow(
    channel: IptvShownChannel,
    nowNext: IptvNowNext?,
    nowSec: Long,
    favorite: Boolean,
    recording: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onNowClick: (IptvNowNext) -> Unit,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            channel.number,
            fontSize = 13.sp,
            color = IptvDim,
            modifier = Modifier.width(36.dp),
            maxLines = 1,
        )
        IptvLogo(
            url = channel.channel.logo,
            fallback = channel.channel.name,
            modifier = Modifier.size(width = 64.dp, height = 40.dp).iptvLogoTile(),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (recording) {
                    Box(Modifier.size(8.dp).background(LiveRed, CircleShape))
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    channel.channel.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SiloOnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (favorite) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Filled.Star, null, tint = FavoriteYellow, modifier = Modifier.size(12.dp))
                }
            }
            val now = nowNext?.now
            if (now != null) {
                Text(
                    "${IptvGuideText.clock(now.startSec)}  ${now.title}",
                    fontSize = 13.sp,
                    color = SiloOnSurface.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.combinedClickable(onClick = { onNowClick(nowNext) }, onLongClick = onLongClick),
                )
                LinearProgressIndicator(
                    progress = { IptvGuideText.progress(now, nowSec) },
                    modifier = Modifier.fillMaxWidth(0.9f).height(3.dp),
                    color = SiloOnSurface,
                    trackColor = SiloOnSurface.copy(alpha = 0.15f),
                    drawStopIndicator = {},
                )
            } else if (nowNext != null) {
                Text(stringResource(CommonR.string.fork_iptv_player_noGuide), fontSize = 13.sp, color = IptvDim, maxLines = 1)
            }
            nowNext?.next?.let { next ->
                Text(
                    "${stringResource(CommonR.string.fork_iptv_player_next)} ${IptvGuideText.clock(next.startSec)}  ${next.title}",
                    fontSize = 12.sp,
                    color = IptvDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

/** An empty-list message in the tab body. */
@Composable
internal fun LiveTvEmptyText(text: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.TopCenter) {
        Text(text, color = IptvDim, fontSize = 15.sp, modifier = Modifier.padding(top = 48.dp))
    }
}
