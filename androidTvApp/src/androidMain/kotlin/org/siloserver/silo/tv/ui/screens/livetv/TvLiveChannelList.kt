package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import org.siloserver.silo.common.iptv.IptvNowNext
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.ui.IptvGuideText
import org.siloserver.silo.tv.ui.theme.FocusedContent

/**
 * The Channels and Favorites lists: number, logo, name, what is on now with
 * its progress and what is next, a red dot while recording and a star for
 * favourites. OK runs [onClick] (play), holding OK or Menu [onLongClick]
 * (favourite). Only the rows on screen read their now/next.
 */
@OptIn(FlowPreview::class)
@Composable
internal fun TvLiveChannelList(
    viewModel: TvLiveTvViewModel,
    state: TvLiveUiState,
    channels: List<IptvShownChannel>,
    listState: LazyListState,
    restoreIndex: Int,
    restoreFocusRequester: FocusRequester,
    onFocusedIndex: (Int) -> Unit,
    onClick: (Int, IptvShownChannel) -> Unit,
    onLongClick: (Int, IptvShownChannel) -> Unit,
    modifier: Modifier = Modifier,
    trailingLabel: ((Int) -> String?)? = null,
) {
    val nowNext by viewModel.nowNext.collectAsState()
    val recorder by viewModel.recorder.state.collectAsState()
    val current by rememberUpdatedState(channels)
    val nowSec by produceState(System.currentTimeMillis() / 1000) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis() / 1000
        }
    }
    LaunchedEffect(viewModel, listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            (info.visibleItemsInfo.firstOrNull()?.index ?: 0) to (info.visibleItemsInfo.lastOrNull()?.index ?: 0)
        }.debounce(120).collect { (first, last) ->
            viewModel.requestNowNext(rowsWindow(current.map { it.ref }, first, last, buffer = 3))
        }
    }
    LaunchedEffect(nowNext.isEmpty()) {
        if (nowNext.isEmpty() && current.isNotEmpty()) {
            val info = listState.layoutInfo
            viewModel.requestNowNext(
                rowsWindow(current.map { it.ref }, info.visibleItemsInfo.firstOrNull()?.index ?: 0, info.visibleItemsInfo.lastOrNull()?.index ?: 8, 3),
            )
        }
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(bottom = 40.dp),
    ) {
        itemsIndexed(channels, key = { _, ch -> "${ch.ref.sourceId}\u0000${ch.ref.channelId}" }) { index, ch ->
            TvLiveChannelRow(
                channel = ch,
                nowNext = nowNext[ch.ref],
                nowSec = nowSec,
                favorite = ch.ref in state.favoriteRefs,
                recording = recorder.isRecordingChannel(ch.ref.sourceId, ch.ref.channelId),
                trailing = trailingLabel?.invoke(index),
                focusRequester = restoreFocusRequester.takeIf { index == restoreIndex },
                onFocused = { onFocusedIndex(index) },
                onClick = { onClick(index, ch) },
                onLongClick = { onLongClick(index, ch) },
            )
        }
    }
}

@Composable
internal fun TvLiveChannelRow(
    channel: IptvShownChannel,
    nowNext: IptvNowNext?,
    nowSec: Long,
    favorite: Boolean,
    recording: Boolean,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    trailing: String? = null,
) {
    TvIptvListRow(
        onClick = onClick,
        onLongClick = onLongClick,
        focusRequester = focusRequester,
        onFocused = onFocused,
        height = 66.dp,
    ) { focused ->
        val fg = if (focused) FocusedContent else Color.White
        val muted = fg.copy(alpha = 0.65f)
        Text(channel.number, color = muted, fontSize = 15.sp, maxLines = 1, modifier = Modifier.width(44.dp))
        TvIptvChannelLogo(channel.channel.logo, "", 38.dp, dark = focused)
        Column(Modifier.width(220.dp)) {
            Text(channel.channel.name, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            channel.channel.group?.let { Text(it, color = muted, style = IptvSmallText, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Column(Modifier.weight(1f)) {
            val now = nowNext?.now
            if (now != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(now.title, color = fg, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Text(IptvGuideText.span(now), color = muted, style = IptvSmallText, maxLines = 1)
                }
                TvIptvBar(IptvGuideText.progress(now, nowSec), fg, Modifier.fillMaxWidth(0.8f).padding(vertical = 3.dp))
            }
            nowNext?.next?.let { next ->
                Text(
                    "${IptvGuideText.clock(next.startSec)}  ${next.title}",
                    color = muted,
                    style = IptvSmallText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) Text(trailing, color = muted, style = IptvSmallText, maxLines = 1)
        Box(Modifier.width(40.dp), contentAlignment = Alignment.CenterEnd) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (recording) TvIptvRecBadge()
                if (favorite) Icon(Icons.Filled.Star, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
            }
        }
    }
}
