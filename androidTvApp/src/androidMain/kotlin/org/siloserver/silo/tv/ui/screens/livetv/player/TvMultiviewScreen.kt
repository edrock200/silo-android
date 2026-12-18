package org.siloserver.silo.tv.ui.screens.livetv.player

import org.siloserver.silo.common.iptv.ui.IptvBackgroundEffect
import org.siloserver.silo.tv.ui.screens.livetv.IptvSmallText
import org.siloserver.silo.tv.ui.screens.livetv.claimIptvFocus
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import org.koin.compose.viewmodel.koinViewModel
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.iptv.player.multiview.IptvMultiviewViewModel
import org.siloserver.silo.common.iptv.player.multiview.MultiviewLayout
import org.siloserver.silo.common.iptv.player.multiview.MultiviewTileState
import org.siloserver.silo.common.iptv.player.multiview.MultiviewTileStatus
import org.siloserver.silo.common.iptv.ui.IptvKeepScreenOn
import org.siloserver.silo.common.iptv.ui.IptvVideoSurface
import org.siloserver.silo.tv.ui.components.TvSecondaryPillButton
import org.siloserver.silo.tv.ui.components.TvTextInputDialog
import org.siloserver.silo.tv.ui.screens.player.TvPlayerRemoteKeyBridge

/**
 * 2/4-channel multiview on TV. The highlighted box plays its sound; D-pad
 * moves between boxes; OK (on a playing box), a long press or Menu opens the
 * side picker (search, Remove channel); OK on a failed box tries again;
 * Channel±/Page± step the box through the channel list. Back closes the
 * picker, then leaves.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvMultiviewScreen(
    sourceId: String?,
    channelId: String?,
    onExit: () -> Unit,
    viewModel: IptvMultiviewViewModel = koinViewModel(),
) {
    LaunchedEffect(Unit) { viewModel.start(sourceId, channelId) }
    val state by viewModel.state.collectAsState()
    var pickerFor by remember { mutableStateOf<Int?>(null) }
    val boxFocus = remember { List(4) { FocusRequester() } }

    IptvKeepScreenOn(state.tiles.any { it.channel != null })
    // Nothing streams in the background: stop on ON_STOP, resume on ON_START.
    IptvBackgroundEffect(onBackground = viewModel::onBackground, onForeground = viewModel::onForeground)
    LaunchedEffect(Unit) {
        claimIptvFocus { boxFocus[0] }
    }
    LaunchedEffect(pickerFor) {
        if (pickerFor == null) {
            claimIptvFocus { boxFocus[state.focusedIndex.coerceIn(0, state.tiles.size - 1)] }
        }
    }

    val pickerOpen by rememberUpdatedState(pickerFor != null)
    val focused by rememberUpdatedState(state.focusedIndex)
    DisposableEffect(viewModel) {
        val consumed = HashSet<Int>()
        val handler: (KeyEvent) -> Boolean = handler@{ event ->
            if (pickerOpen) return@handler false
            val code = event.keyCode
            if (event.action != KeyEvent.ACTION_DOWN) return@handler consumed.remove(code)
            val taken = when (code) {
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { viewModel.step(1); true }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { viewModel.step(-1); true }
                KeyEvent.KEYCODE_MENU -> {
                    if (event.repeatCount == 0) pickerFor = focused
                    true
                }
                else -> false
            }
            if (taken) consumed += code
            taken
        }
        TvPlayerRemoteKeyBridge.install(handler, inWatchParty = false)
        onDispose { TvPlayerRemoteKeyBridge.clear(handler) }
    }
    BackHandler(enabled = pickerFor != null) { pickerFor = null }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(CommonR.string.fork_iptv_player_multiviewTitle), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(20.dp))
                TvSecondaryPillButton(
                    Icons.Filled.GridView,
                    stringResource(
                        if (state.layout == MultiviewLayout.FOUR) CommonR.string.fork_iptv_player_multiviewTwo
                        else CommonR.string.fork_iptv_player_multiviewFour,
                    ),
                    viewModel::toggleLayout,
                )
                Spacer(Modifier.width(20.dp))
                Text(
                    stringResource(CommonR.string.fork_iptv_player_multiviewHintTv),
                    color = IptvDim,
                    style = IptvSmallText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(14.dp))
            val rows = if (state.layout == MultiviewLayout.TWO) listOf(listOf(0, 1)) else listOf(listOf(0, 1), listOf(2, 3))
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
            ) {
                rows.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().weight(1f)) {
                        row.forEach { index ->
                            val tile = state.tiles.getOrNull(index) ?: MultiviewTileState()
                            MultiviewBox(
                                tile = tile,
                                focused = state.focusedIndex == index,
                                audible = state.audioIndex == index,
                                player = tile.playerId?.let(viewModel.backend::playerOf),
                                focusRequester = boxFocus[index],
                                onFocused = { viewModel.focus(index) },
                                onClick = {
                                    if (tile.status == MultiviewTileStatus.FAILED && tile.channel != null) viewModel.retry(index)
                                    else pickerFor = index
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
            ChannelPicker(
                viewModel = viewModel,
                hasChannel = state.tiles.getOrNull(index)?.channel != null,
                onPick = { channel ->
                    viewModel.pick(index, channel)
                    pickerFor = null
                },
                onRemove = {
                    viewModel.remove(index)
                    pickerFor = null
                },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MultiviewBox(
    tile: MultiviewTileState,
    focused: Boolean,
    audible: Boolean,
    player: androidx.media3.common.Player?,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color(0xFF16161A))
            .border(if (focused) 3.dp else 1.dp, if (focused) Color.White else Color.White.copy(alpha = 0.15f), shape)
            .focusRequester(focusRequester)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onLongClick = onLongClick,
                onClick = onClick,
            ),
    ) {
        if (tile.channel != null) {
            IptvVideoSurface(player = player, modifier = Modifier.fillMaxSize().padding(3.dp))
        }
        when {
            tile.channel == null -> Text(
                stringResource(CommonR.string.fork_iptv_player_multiviewChoose),
                color = IptvDim,
                fontSize = 16.sp,
                modifier = Modifier.align(Alignment.Center),
            )
            tile.status == MultiviewTileStatus.LOADING || tile.status == MultiviewTileStatus.RECONNECTING ->
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp))
                    if (tile.status == MultiviewTileStatus.RECONNECTING) {
                        Text(stringResource(CommonR.string.fork_iptv_player_reconnecting), color = Color.White, style = IptvSmallText)
                    }
                }
            tile.status == MultiviewTileStatus.FAILED -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(CommonR.string.fork_iptv_player_multiviewNotPlaying), color = Color.White, fontSize = 15.sp)
                Text(stringResource(CommonR.string.fork_iptv_player_tryAgain), color = IptvDim, style = IptvSmallText)
            }
            else -> Unit
        }
        tile.channel?.let { ch ->
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .background(Color(0x99000000), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (audible) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text("${ch.number}  ${ch.channel.name}", color = Color.White, style = IptvSmallText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ChannelPicker(
    viewModel: IptvMultiviewViewModel,
    hasChannel: Boolean,
    onPick: (org.siloserver.silo.common.iptv.IptvShownChannel) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier,
) {
    val all by viewModel.channels.collectAsState()
    val nowNext by viewModel.nowNext.values.collectAsState()
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    val shown = remember(all, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) all else all.filter { it.channel.name.lowercase().contains(q) || it.number.startsWith(q) }
    }
    val listState = rememberLazyListState()
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        claimIptvFocus { firstFocus }
    }
    LaunchedEffect(listState, shown) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }.collect { visible ->
            // Rows 0 and 1 are the search and remove rows.
            viewModel.nowNext.load(visible.mapNotNull { shown.getOrNull(it - 2)?.ref })
        }
    }
    Column(
        modifier = modifier
            .width(520.dp)
            .fillMaxHeight()
            .background(IptvPanel)
            .padding(horizontal = 20.dp, vertical = 24.dp),
    ) {
        Text(stringResource(CommonR.string.fork_iptv_player_multiviewChoose), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f)) {
            item(key = "search") {
                TvIptvRow(onClick = { searching = true }, modifier = Modifier.fillMaxWidth().focusRequester(firstFocus)) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(query.ifEmpty { stringResource(CommonR.string.fork_iptv_player_multiviewSearch) }, color = if (query.isEmpty()) IptvDim else Color.White, fontSize = 16.sp)
                }
            }
            item(key = "remove") {
                if (hasChannel) {
                    TvIptvRow(onClick = onRemove, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Delete, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(CommonR.string.fork_iptv_player_multiviewRemove), color = Color.White, fontSize = 16.sp)
                    }
                }
            }
            items(shown, key = { "${it.channel.sourceId}\u0000${it.channel.id}" }) { channel ->
                TvIptvRow(onClick = { onPick(channel) }, modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                    Text(channel.number, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.width(48.dp))
                    TvIptvLogo(channel, 24.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(channel.channel.name, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        nowNext[channel.ref]?.now?.let {
                            Text(it.title, color = IptvDim, style = IptvSmallText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
    if (searching) {
        TvTextInputDialog(
            title = stringResource(CommonR.string.fork_iptv_player_multiviewSearch),
            label = stringResource(CommonR.string.fork_iptv_player_multiviewSearch),
            confirmLabel = stringResource(CommonR.string.fork_iptv_player_multiviewSearch),
            onConfirm = {
                query = it
                searching = false
            },
            onDismiss = { searching = false },
            initialValue = query,
            allowBlank = true,
        )
    }
}
