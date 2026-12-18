package org.siloserver.silo.android.ui.screens.livetv.player

import org.siloserver.silo.common.iptv.ui.IptvBackgroundEffect
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.koin.compose.viewmodel.koinViewModel
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.IptvShownChannel
import org.siloserver.silo.common.iptv.player.multiview.IptvMultiviewViewModel
import org.siloserver.silo.common.iptv.player.multiview.MultiviewLayout
import org.siloserver.silo.common.iptv.player.multiview.MultiviewTileState
import org.siloserver.silo.common.iptv.player.multiview.MultiviewTileStatus
import org.siloserver.silo.common.iptv.ui.IptvKeepScreenOn
import org.siloserver.silo.common.iptv.ui.IptvVideoSurface

/**
 * Phone/tablet multiview: tap a box to hear it (a failed box: try again, an
 * empty one: pick a channel), long-press to choose its channel (search,
 * Remove channel), the grid button switches between 2 and 4 boxes.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MultiviewScreen(
    sourceId: String?,
    channelId: String?,
    onExit: () -> Unit,
    viewModel: IptvMultiviewViewModel = koinViewModel(),
) {
    LaunchedEffect(Unit) { viewModel.start(sourceId, channelId) }
    val state by viewModel.state.collectAsState()
    var pickerFor by remember { mutableStateOf<Int?>(null) }
    IptvPhoneFullScreen()
    IptvKeepScreenOn(state.tiles.any { it.channel != null })
    // Nothing streams in the background: stop on ON_STOP, resume on ON_START.
    IptvBackgroundEffect(onBackground = viewModel::onBackground, onForeground = viewModel::onForeground)

    Column(Modifier.fillMaxSize().background(Color.Black).padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onExit) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = Color.White) }
            Text(stringResource(CommonR.string.fork_iptv_player_multiviewTitle), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(CommonR.string.fork_iptv_player_multiviewHintPhone),
                color = PhoneDim,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = viewModel::toggleLayout) {
                Icon(Icons.Filled.GridView, contentDescription = null, tint = Color.White)
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(
                        if (state.layout == MultiviewLayout.FOUR) CommonR.string.fork_iptv_player_multiviewTwo
                        else CommonR.string.fork_iptv_player_multiviewFour,
                    ),
                    color = Color.White,
                )
            }
        }
        val rows = if (state.layout == MultiviewLayout.TWO) listOf(listOf(0, 1)) else listOf(listOf(0, 1), listOf(2, 3))
        Column(
            Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            rows.forEach { row ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().weight(1f),
                ) {
                    row.forEach { index ->
                        val tile = state.tiles.getOrNull(index) ?: MultiviewTileState()
                        PhoneBox(
                            tile = tile,
                            selected = state.focusedIndex == index,
                            audible = state.audioIndex == index,
                            player = tile.playerId?.let(viewModel.backend::playerOf),
                            onClick = {
                                when {
                                    tile.channel == null -> pickerFor = index
                                    tile.status == MultiviewTileStatus.FAILED -> viewModel.retry(index)
                                    else -> viewModel.focus(index)
                                }
                            },
                            onLongClick = { pickerFor = index },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            }
        }
    }

    pickerFor?.let { index ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { pickerFor = null }, sheetState = sheetState) {
            PhonePicker(
                viewModel = viewModel,
                hasChannel = state.tiles.getOrNull(index)?.channel != null,
                onPick = {
                    viewModel.pick(index, it)
                    pickerFor = null
                },
                onRemove = {
                    viewModel.remove(index)
                    pickerFor = null
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhoneBox(
    tile: MultiviewTileState,
    selected: Boolean,
    audible: Boolean,
    player: androidx.media3.common.Player?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier
            .clip(shape)
            .background(Color(0xFF16161A))
            .border(if (selected) 2.dp else 1.dp, if (selected) Color.White else Color.White.copy(alpha = 0.15f), shape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        if (tile.channel != null) IptvVideoSurface(player = player, modifier = Modifier.fillMaxSize().padding(2.dp))
        when {
            tile.channel == null -> Text(stringResource(CommonR.string.fork_iptv_player_multiviewChoose), color = PhoneDim, fontSize = 13.sp, modifier = Modifier.align(Alignment.Center))
            tile.status == MultiviewTileStatus.LOADING || tile.status == MultiviewTileStatus.RECONNECTING ->
                CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center).size(24.dp))
            tile.status == MultiviewTileStatus.FAILED -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(CommonR.string.fork_iptv_player_multiviewNotPlaying), color = Color.White, fontSize = 13.sp)
                Text(stringResource(CommonR.string.fork_iptv_player_tryAgain), color = PhoneDim, fontSize = 12.sp)
            }
            else -> Unit
        }
        tile.channel?.let { ch ->
            Row(
                Modifier.align(Alignment.BottomStart).padding(6.dp).background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (audible) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text("${ch.number}  ${ch.channel.name}", color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun PhonePicker(
    viewModel: IptvMultiviewViewModel,
    hasChannel: Boolean,
    onPick: (IptvShownChannel) -> Unit,
    onRemove: () -> Unit,
) {
    val all by viewModel.channels.collectAsState()
    val nowNext by viewModel.nowNext.values.collectAsState()
    var query by remember { mutableStateOf("") }
    val shown = remember(all, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) all else all.filter { it.channel.name.lowercase().contains(q) || it.number.startsWith(q) }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(listState, shown) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }.collect { visible ->
            viewModel.nowNext.load(visible.mapNotNull { shown.getOrNull(it)?.ref })
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            label = { Text(stringResource(CommonR.string.fork_iptv_player_multiviewSearch)) },
            modifier = Modifier.fillMaxWidth(),
        )
        if (hasChannel) {
            TextButton(onClick = onRemove) {
                Icon(Icons.Filled.Delete, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(CommonR.string.fork_iptv_player_multiviewRemove))
            }
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().height(400.dp)) {
            items(shown, key = { "${it.channel.sourceId}\u0000${it.channel.id}" }) { channel ->
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(channel) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(channel.number, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.width(48.dp))
                    PhoneLogo(channel, 24.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(channel.channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        nowNext[channel.ref]?.now?.let { Text(it.title, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
